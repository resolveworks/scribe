#!/usr/bin/env python3
"""Regenerate the checked-in catalog (Python 3.11+ and git; no app build).

Run tools/generate-sherpa-catalog.py [--sherpa ~/Projects/sherpa-onnx].
For byte-for-byte replay, pass --assets-json with a saved response from the
GitHub API URL below. The release index is live; the Sherpa source is not.
Use --check to compare against the checked-in output without overwriting it.
"""

import argparse
import ast
import json
import re
import subprocess
import sys
import tomllib
from dataclasses import dataclass
from fnmatch import fnmatchcase
from pathlib import Path
from urllib.request import Request, urlopen

VERSION = "2.0.3"
COMMIT = "38016c6e0622e90bf417c35e8b47e0eb805af417"
REPO = "k2-fsa/sherpa-onnx"
RELEASE = "asr-models"
API_URL = f"https://api.github.com/repos/{REPO}/releases/tags/{RELEASE}"
DOWNLOAD_URL = f"https://github.com/{REPO}/releases/download/{RELEASE}/"
SUFFIX = ".tar.bz2"
ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "app/src/main/kotlin/works/resolve/scribe/GeneratedSherpaCatalog.kt"
KOTLIN_API = "sherpa-onnx/kotlin-api"


@dataclass(frozen=True)
class Asset:
    name: str
    size: int
    sha256: str | None

    def config(self):
        return Call(
            "SherpaAsset",
            {"name": self.name, "sizeBytes": self.size, "sha256": self.sha256},
        )


@dataclass(frozen=True)
class Call:
    name: str
    args: dict


@dataclass(frozen=True)
class ModelPath:
    name: str

    def __post_init__(self):
        if any(
            not re.fullmatch(r"[\w.-]+", part, flags=re.ASCII) or part in {".", ".."}
            for part in self.name.split("/")
        ):
            raise ValueError(f"Not an archive-relative path: {self.name!r}")


@dataclass(frozen=True)
class ConfigLambda:
    value: Call


def release_assets(snapshot):
    if snapshot:
        data = json.loads(snapshot.read_bytes())
    else:
        request = Request(API_URL, headers={"Accept": "application/vnd.github+json"})
        with urlopen(request, timeout=60) as response:
            data = json.load(response)
    if data["tag_name"] != RELEASE:
        raise ValueError(f"Expected the {RELEASE} release index")
    assets = {}
    for entry in data["assets"]:
        name, size, digest = entry["name"], entry["size"], entry.get("digest")
        if (
            name in assets
            or type(size) is not int
            or size <= 0
            or entry["state"] != "uploaded"
        ):
            raise ValueError(f"Invalid or duplicate release asset: {name}")
        if digest is not None and not re.fullmatch(r"sha256:[0-9a-fA-F]{64}", digest):
            raise ValueError(f"Invalid release digest: {name}: {digest}")
        assets[name] = Asset(name, size, digest[7:].lower() if digest else None)
    return assets


def python_models(source):
    """Only decode literal dataclass arguments; never import the upstream script."""
    tree = ast.parse(source)
    cls = next(
        node
        for node in tree.body
        if isinstance(node, ast.ClassDef) and node.name == "Model"
    )
    # The only non-literal default in these sources is field(default_factory=dict).
    defaults = {
        node.target.id: ast.literal_eval(node.value)
        for node in cls.body
        if isinstance(node, ast.AnnAssign)
        and node.value is not None
        and not isinstance(node.value, ast.Call)
    }
    function = next(
        node
        for node in tree.body
        if isinstance(node, ast.FunctionDef) and node.name == "get_models"
    )
    # The Tauri function returns a list; the Android function assigns it first.
    statement = function.body[0]
    if not isinstance(statement, (ast.Assign, ast.Return)) or not isinstance(
        statement.value, ast.List
    ):
        raise TypeError("Expected a literal model list in get_models()")
    for item in statement.value.elts:
        if (
            not isinstance(item, ast.Call)
            or not isinstance(item.func, ast.Name)
            or item.func.id != "Model"
            or item.args
            or any(k.arg is None for k in item.keywords)
        ):
            raise ValueError("Expected Model(...) with literal keyword arguments")
        yield defaults | {k.arg: ast.literal_eval(k.value) for k in item.keywords}


def call_tree(text):
    """Pinned Kotlin constructors are also simple Python call expressions.

    This is a data-only decoder for that subset, not a Kotlin/Dart evaluator.
    Paths are resolved separately, after joining the preset to an archive.
    """

    def decode(node):
        if (
            isinstance(node, ast.Call)
            and isinstance(node.func, ast.Name)
            and not node.args
            and all(k.arg is not None for k in node.keywords)
        ):
            return Call(node.func.id, {k.arg: decode(k.value) for k in node.keywords})
        if isinstance(node, ast.Name) and node.id in {"true", "false"}:
            return node.id == "true"
        if isinstance(node, ast.Constant) and type(node.value) in {str, int}:
            return node.value
        raise ValueError(f"Unsupported model config expression: {ast.unparse(node)}")

    return decode(ast.parse(text.strip(), mode="eval").body)


def kotlin_presets(source, function, config_type):
    switch = source.split(f"fun {function}(type: Int)", 1)[1].split("return null", 1)[0]
    cases = re.findall(
        r"^        (\d+) -> \{\n(.*?)^        \}$", switch, re.MULTILINE | re.DOTALL
    )
    if not cases or len(cases) != len(re.findall(r"^\s*\d+ ->", switch, re.MULTILINE)):
        raise ValueError(f"Unexpected {function} switch structure")
    for index, body in cases:
        root, expression = re.fullmatch(
            rf'(?:\s*//[^\n]*\n)*\s*val modelDir\s*=\s*"([^"]+)"\s*return ({config_type}\(.*\))\s*',
            body,
            re.DOTALL,
        ).groups()
        config = call_tree(
            re.sub(r"^\s*//[^\n]*\n", "", expression, flags=re.MULTILINE)
        )
        if config.args.get("provider", "cpu") == "cpu":
            yield int(index), root, config


def relative_paths(config):
    def rebase(value):
        if isinstance(value, Call):
            return Call(
                value.name, {key: rebase(arg) for key, arg in value.args.items()}
            )
        if isinstance(value, str) and value.startswith("$modelDir/"):
            return ModelPath(value.removeprefix("$modelDir/"))
        if isinstance(value, str) and "$" in value:
            raise ValueError(f"Unexpected path interpolation: {value}")
        return value

    return rebase(config)


def flutter_presets(source, matrix):
    entries = next(
        node.value
        for node in ast.parse(matrix).body
        if isinstance(node, ast.Assign)
        and any(
            isinstance(target, ast.Name) and target.id == "STREAMING_ASR_MODELS"
            for target in node.targets
        )
    )
    cases = dict(
        re.findall(
            r"^    case (\d+):\n(.*?)(?=^    (?:case|default))",
            source,
            re.MULTILINE | re.DOTALL,
        )
    )
    for index, root, archive, rules, commands in ast.literal_eval(entries):
        case = cases.pop(str(index))
        if root + SUFFIX != archive:
            skip(root, "Flutter archive basename and root directory differ")
            continue
        actual_root, expression = re.fullmatch(
            r"\s*final modelDir\s*=\s*'assets/([^']+)';\s*return (sherpa_onnx\..*);\s*",
            case,
            re.DOTALL,
        ).groups()
        if actual_root != root:
            raise ValueError(f"Flutter preset {index} and release matrix disagree")
        expression = re.sub(r"^\s*//[^\n]*\n", "", expression, flags=re.MULTILINE)
        expression = re.sub(
            r"await copyAssetFile\(\s*('\$modelDir/[^']+')\s*\)", r"\1", expression
        )
        expression = re.sub(r"\b(\w+):\s+", r"\1=", expression).replace(
            "sherpa_onnx.", ""
        )
        yield root, relative_paths(call_tree(expression)), rules, commands
    if cases:
        raise ValueError(f"Missing Flutter release matrix rows: {', '.join(cases)}")


# Tauri Rust field -> Kotlin API constructor and field. File names never live here.
OFFLINE_FAMILIES = {
    "paraformer": ("paraformer", "Paraformer"),
    "transducer": ("transducer", "Transducer"),
    "whisper": ("whisper", "Whisper"),
    "nemo_ctc": ("nemo", "NemoEncDecCtc"),
    "sense_voice": ("senseVoice", "SenseVoice"),
    "telespeech_ctc": ("teleSpeech", None),
    "moonshine": ("moonshine", "Moonshine"),
    "moonshine_v2": ("moonshine", "Moonshine"),
    "fire_red_asr": ("fireRedAsr", "FireRedAsr"),
    "dolphin": ("dolphin", "Dolphin"),
    "zipformer_ctc": ("zipformerCtc", "ZipformerCtc"),
    "canary": ("canary", "Canary"),
    "wenet_ctc": ("wenetCtc", "WenetCtc"),
    "omnilingual": ("omnilingual", "OmnilingualAsrCtc"),
    "medasr": ("medasr", "MedAsrCtc"),
    "funasr_nano": ("funasrNano", "FunAsrNano"),
    "fire_red_asr_ctc": ("fireRedAsrCtc", "FireRedAsrCtc"),
    "qwen3_asr": ("qwen3Asr", "Qwen3Asr"),
}


def offline_config(model, kotlin):
    family = model["family"]
    if family not in OFFLINE_FAMILIES or not model.get("files"):
        return None
    field, constructor = OFFLINE_FAMILIES[family]
    files = {
        re.sub(r"_([a-z])", lambda m: m[1].upper(), key): ModelPath(path)
        for key, path in model["files"].items()
    }
    # The Tauri Rust renderer uses tokens.txt as a best-effort fallback; consult
    # the matching Kotlin preset for the actual path (notably Whisper), or ""
    # when the model uses its own tokenizer. Do not invent a token path.
    if model["tokens"]:
        tokens = ModelPath(model["tokens"])
    elif kotlin and "tokens" in kotlin.args:
        tokens = kotlin.args["tokens"]
    else:
        return None
    fields = files.copy()
    if family == "whisper":
        # Tauri leaves Rust tail_paddings at zero, which the C API maps to -1
        # (automatic). JNI uses the Kotlin value verbatim; its default is 1000.
        fields |= {
            "language": model["language"],
            "task": model["task"],
            "tailPaddings": -1,
        }
    elif family == "sense_voice":
        fields["useInverseTextNormalization"] = model["use_itn"]
    elif family == "canary":
        fields |= {
            "srcLang": model["src_lang"],
            "tgtLang": model["tgt_lang"],
            "usePnc": model["use_pnc"],
        }
    args = {
        field: Call(f"Offline{constructor}ModelConfig", fields)
        if constructor
        else files["model"],
        "tokens": tokens,
        "numThreads": model["num_threads"],
    }
    if model["model_type"]:
        args["modelType"] = model["model_type"]
    return Call("OfflineModelConfig", args)


def paths_in(config):
    for value in config.args.values():
        if isinstance(value, ModelPath):
            yield value.name
        elif isinstance(value, Call):
            yield from paths_in(value)


def archive_ready(root, files, rules, commands, confirmed_paths):
    """Allow only pruning, cd/listing, and the known optional rule download.

    An upstream pruning command that removes a configured path is suspect unless
    an independent preset confirms the path in the original archive. Tauri's
    Moonshine v1 commands, for example, delete the preprocessor that its own
    config and Android's unpruned config both use. We keep it. Never run these
    snippets or include presets that depend on a transformation.
    """
    check_paths = {
        path
        for file in files
        if file not in confirmed_paths
        for path in (Path(root, file), *Path(root, file).parents)
    }
    prefix = ""
    for line in map(str.strip, commands.splitlines()):
        if not line or line.startswith(("#", "ls ")) or line == "fi":
            continue
        if rules and (
            line == f"if [ ! -f {rules} ]; then"
            or re.fullmatch(rf"curl -[fSL]+ -O {re.escape(DOWNLOAD_URL + rules)}", line)
        ):
            continue
        line = line.replace("$model_name", root)
        if line == f"pushd {root}":
            prefix = root + "/"
        elif line == "popd":
            prefix = ""
        elif removal := re.fullmatch(r"rm(?: -[frv]+)? ([\w./*? -]+)", line):
            for pattern in removal[1].split():
                if any(
                    fnmatchcase(str(path), prefix + pattern) for path in check_paths
                ):
                    return False
        else:
            return False
    return True


def skip(root, reason):
    print(f"Skipping {root}: {reason}", file=sys.stderr)


def model_entry(
    assets,
    root,
    config,
    kind,
    languages=None,
    rules="",
    commands="",
    confirmed_paths=(),
):
    archive = assets.get(root + SUFFIX)
    if not archive:
        skip(root, "no matching release archive")
        return None
    ModelPath(root)
    if "/" in root:
        raise ValueError(f"Expected model ID to be a single directory: {root}")
    files = list(dict.fromkeys(paths_in(config)))
    if not files or not archive_ready(root, files, rules, commands, confirmed_paths):
        skip(
            root,
            "upstream package preparation cannot be reproduced by copying the configured paths",
        )
        return None
    opts = {"modelConfig": Call(config.name, config.args | {"debug": False})}
    args = {
        "id": root,
        "sizeBytes": archive.size,
        "sha256": archive.sha256,
        "files": files,
        "streaming": kind == "Online",
        "config": ConfigLambda(
            Call(f"SherpaConfig.{kind}", {"": Call(f"{kind}RecognizerConfig", opts)})
        ),
    }
    if languages:
        args["languages"] = languages
    if rules:
        if rules not in assets:
            print(
                f"Omitting optional {rules} for {root}: no matching release asset",
                file=sys.stderr,
            )
        else:
            opts["ruleFsts"] = ModelPath(rules)
            args["extras"] = [assets[rules].config()]
    return Call("SpeechModel", args)


def collect_models(source, assets):
    online = list(
        kotlin_presets(
            source(f"{KOTLIN_API}/OnlineRecognizer.kt"),
            "getModelConfig",
            "OnlineModelConfig",
        )
    )
    apk = {
        m["idx"]: m
        for m in python_models(source("scripts/apk/generate-asr-apk-script.py"))
    }
    flutter = list(
        flutter_presets(
            source("flutter-examples/streaming_asr/lib/online_model.dart"),
            source(".github/scripts/flutter/generate_streaming_asr_matrix.py"),
        )
    )
    # Optional language labels in Flutter's published example table.
    example = source("flutter/sherpa_onnx/example/example.md")
    labels = {
        root: label.split(", ", 1)[0]
        for label, root in re.findall(
            r"^#### [^\n]+? \(([^()\n]+)\)\n\nASR model: (\S+)", example, re.MULTILINE
        )
    }
    models = {}

    # Prefer the Kotlin preset used by upstream's APK when variants share the
    # same archive; otherwise use the first Kotlin preset for that archive.
    def apk_match(preset):
        index, root, _ = preset
        return apk.get(index, {}).get("model_name") == root

    for preset in sorted(online, key=lambda p: not apk_match(p)):
        index, root, config = preset
        if root in models:
            continue
        metadata = apk[index] if apk_match(preset) else {}
        lang = metadata.get("lang", "").removeprefix("bilingual_").replace("_", ", ")
        entry = model_entry(
            assets,
            root,
            relative_paths(config),
            "Online",
            labels.get(root, lang),
            metadata.get("rule_fsts", ""),
            metadata.get("cmd", ""),
        )
        if entry:
            models[root] = entry
    for root, config, rules, commands in flutter:
        if root not in models:
            entry = model_entry(
                assets, root, config, "Online", labels.get(root), rules, commands
            )
            if entry:
                models[root] = entry

    kotlin_offline = {
        root: relative_paths(config)
        for _, root, config in kotlin_presets(
            source(f"{KOTLIN_API}/OfflineRecognizer.kt"),
            "getOfflineModelConfig",
            "OfflineModelConfig",
        )
    }
    for model in python_models(source("scripts/tauri/generate-vad-asr.py")):
        root = model["model_name"]
        kotlin = kotlin_offline.get(root)
        config = offline_config(model, kotlin)
        if config is None:
            skip(root, "no representable offline configuration")
            continue
        # The optional homophone replacer is from a different release (hr-files),
        # not part of the acoustic model. Leave it off, but keep model-native ITN.
        entry = model_entry(
            assets,
            root,
            config,
            "Offline",
            model["lang2"],
            model["rule_fsts"],
            model["cmd"],
            set(paths_in(kotlin)) if kotlin else (),
        )
        if entry:
            if root in models:
                raise ValueError(f"Duplicate model archive: {root}")
            models[root] = entry
    return sorted(
        models.values(), key=lambda m: (not m.args["streaming"], m.args["id"])
    )


def quote(text):
    return json.dumps(text, ensure_ascii=False).replace("$", r"\$")


def render(value, depth=0, prefix="", suffix=""):
    indent = " " * (4 * depth)
    if isinstance(value, ConfigLambda):
        return f"{indent}{prefix}{{ dir ->\n{render(value.value, depth + 1)}\n{indent}}}{suffix}"
    if isinstance(value, ModelPath):
        return render(
            Call("dir.resolve", {"": value.name}),
            depth,
            prefix,
            ".absolutePath" + suffix,
        )
    if isinstance(value, (list, Call)):
        name = "listOf" if isinstance(value, list) else value.name
        args = (
            [("", item) for item in value]
            if isinstance(value, list)
            else list(value.args.items())
        )
        one_line = ", ".join(render(v, prefix=f"{k} = " if k else "") for k, v in args)
        single = f"{indent}{prefix}{name}({one_line}){suffix}"
        if (
            "\n" not in single
            and len(single) <= 100
            and (len(args) <= 1 or isinstance(value, list))
        ):
            return single
        lines = [
            render(
                v, depth + 1, f"{k} = " if k else "", "," if i < len(args) - 1 else ""
            )
            for i, (k, v) in enumerate(args)
        ]
        return "\n".join([f"{indent}{prefix}{name}(", *lines, f"{indent}){suffix}"])
    if value is None:
        literal = "null"
    elif type(value) is bool:
        literal = str(value).lower()
    elif type(value) is int:
        literal = f"{value:_}L" if prefix == "sizeBytes = " else str(value)
    else:
        literal = quote(value)
        if value and len(indent + prefix + literal + suffix) > 100:
            middle = len(value) // 2
            split = value.rfind("-", 0, middle) + 1 or middle
            return f"{indent}{prefix}{quote(value[:split])} +\n{indent}    {quote(value[split:])}{suffix}"
    return f"{indent}{prefix}{literal}{suffix}"


def imports_for(node):
    if isinstance(node, ConfigLambda):
        yield from imports_for(node.value)
    elif isinstance(node, Call):
        if node.name.startswith(("Online", "Offline")):
            yield node.name
        for value in node.args.values():
            yield from imports_for(value)
    elif isinstance(node, list):
        for value in node:
            yield from imports_for(value)


def generate(models, vad):
    imports = "\n".join(
        f"import com.k2fsa.sherpa.onnx.{name}"
        for name in sorted(set(imports_for(models)))
    )
    return f"""// Generated by tools/generate-sherpa-catalog.py. Do not edit by hand.
// Sherpa-ONNX v{VERSION} ({COMMIT}), GitHub {RELEASE} release assets.
package works.resolve.scribe

{imports}

internal object GeneratedSherpaCatalog {{
{render(vad.config(), 1, "val vad: SherpaAsset = ")}

{render(models, 1, "val models: List<SpeechModel> = ")}
}}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--sherpa", type=Path, default=Path.home() / "Projects/sherpa-onnx"
    )
    parser.add_argument(
        "--assets-json", type=Path, help="saved GitHub release API response"
    )
    parser.add_argument(
        "--check", action="store_true", help="compare output, don't write it"
    )
    args = parser.parse_args()

    version = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text())[
        "versions"
    ]["sherpaOnnx"]
    if version != VERSION:
        parser.error(f"App pins Sherpa {version}, but generator reads {VERSION}")

    def source(path):
        return subprocess.check_output(
            ["git", "-C", str(args.sherpa), "show", f"{COMMIT}:{path}"],
            encoding="utf-8",
        )

    assets = release_assets(args.assets_json)
    models = collect_models(source, assets)
    online = sum(model.args["streaming"] for model in models)
    if not online or online == len(models):
        parser.error("Expected both online and offline models")
    output = generate(models, assets["silero_vad.onnx"])
    if args.check:
        if OUTPUT.read_bytes() != output.encode("utf-8"):
            parser.error(f"{OUTPUT.relative_to(ROOT)} is out of date")
    else:
        OUTPUT.write_text(output, encoding="utf-8", newline="\n")
    print(
        f"{'Checked' if args.check else 'Generated'} {len(models)} models "
        f"({online} streaming, {len(models) - online} offline) and Silero VAD"
    )


if __name__ == "__main__":
    main()

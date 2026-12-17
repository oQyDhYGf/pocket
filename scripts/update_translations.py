#!/usr/bin/env python3
"""Extract declared UI fallbacks and setting metadata; use --check in CI.

Reusable text is declared with UiText.mark. Dynamic metadata uses UiText.message
so changing arguments does not change its translation key. Existing semantic keys
are preserved; implementation strings are never selected by capitalization.
"""
import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TARGET = ROOT / "src/main/resources/assets/pocket/lang/en_us.json"
TOKEN = re.compile(r"""//[^\n]*|/\*[\s\S]*?\*/|"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|[A-Za-z_$][\w$]*|[^\s]""")
LITERAL = re.compile(r'"(?:[^"\\]|\\.)*"')
METADATA = {
    "toggle": (2, 3), "number": (2, 3), "color": (2, 3),
    "text": (2, 3), "choice": (2, 3, 4),
    "registerBlocks": (1, 2), "registerBoolean": (1,), "follow": (1,),
    "inSection": (0,), "inSubsection": (0,), "summarizedAs": (0,),
    "withOption": (0,), "valueRow": (0, 3), "textRow": (0,),
    "withUnit": (0,), "lineThickness": (2,),
    "box": (0,), "sphere": (0,), "sensorRange": (1,),
    "listenerRange": (2,), "shapeRange": (2,),
}


def key(english):
    value = 0
    encoded = english.encode("utf-16-be")
    for offset in range(0, len(encoded), 2):
        value = (31 * value + int.from_bytes(encoded[offset:offset + 2], "big")) & 0xFFFFFFFF
    slug = re.sub(r"[^a-z0-9]+", "_", english.lower()).strip("_")[:60]
    return f"pocket.text.{slug}.{value:x}"


def calls(source):
    """Tokenize calls, respecting strings/comments and nested argument expressions."""
    tokens = [match.group() for match in TOKEN.finditer(source)
              if not match.group().startswith(("//", "/*"))]
    for index, name in enumerate(tokens[:-1]):
        if tokens[index + 1] != "(" or not re.fullmatch(r"[A-Za-z_$][\w$]*", name):
            continue
        arguments, current, depth = [], [], 0
        for token in tokens[index + 2:]:
            if token in ("(", "[", "{"):
                depth += 1
            elif token in (")", "]", "}"):
                if token == ")" and depth == 0:
                    if current:
                        arguments.append("".join(current))
                    break
                depth -= 1
            if token == "," and depth == 0:
                arguments.append("".join(current))
                current = []
            else:
                current.append(token)
        else:
            continue
        yield name, arguments, tokens[max(0, index - 2):index]


def literals(argument):
    if LITERAL.fullmatch(argument):
        yield json.loads(argument)
    elif "?" in argument and "+" not in argument:
        # A conditional selects complete fallback messages, rather than concatenating fragments.
        for literal in LITERAL.findall(argument):
            yield json.loads(literal)


def messages(source, metric_enum=False):
    for name, arguments, receiver in calls(source):
        if receiver == ["UiText", "."]:
            positions = (0,) if name in ("text", "format", "component", "message", "mark") else ()
        elif name == "register":
            positions = (1, 3, 4, 5) if len(arguments) == 9 else (1, 2, 3)
        elif name == "color" and len(arguments) == 3:
            positions = (1,)
        elif metric_enum and len(arguments) == 4 and name.isupper():
            # (label, group, binary, description) or (label, group, description, options).
            positions = (0, 1, 2, 3)
        else:
            positions = METADATA.get(name, ())
        for position in positions:
            if position < len(arguments):
                for english in literals(arguments[position]):
                    if english:
                        yield english


def collect(root, existing):
    resources = {name: value for name, value in existing.items()
                 if not name.startswith("pocket.text.")}
    for tree in ("src/main/java", "src/client/java"):
        for source in sorted((root / tree).rglob("*.java")):
            if source.name == "UiText.java":
                continue
            for english in messages(source.read_text(), source.name == "BlockMetric.java"):
                resources[key(english)] = english
    return resources


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="fail if the catalog needs regeneration")
    args = parser.parse_args()
    existing = json.loads(TARGET.read_text())
    resources = collect(ROOT, existing)
    if args.check:
        if resources != existing:
            parser.exit(1, "Translation catalog is out of date; run python3 scripts/update_translations.py\n")
    else:
        TARGET.write_text(json.dumps(resources, indent=2, ensure_ascii=False, sort_keys=True) + "\n")


if __name__ == "__main__":
    main()

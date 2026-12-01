#!/usr/bin/env python3
"""Deterministic source inventory; not a compiler-resolved call graph.

Lists every tracked path, declaration and call-like token in Kotlin/Java,
Python AST calls, shell/PowerShell commands, XML and workflow references.
Overload/dynamic/extension targets and generated code require compiler and
runtime verification. No source/media bytes copied into the report.
"""
import ast
import collections
import hashlib
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = "docs/CODE_CONNECTIONS.md"
# Preserve line positions while removing comments and string contents. String
# template expressions are not lexically recovered; compiler validation needed.
MASK = re.compile(r'"""[\s\S]*?"""|/\*[\s\S]*?\*/|//[^\n]*|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'')
KFUN = re.compile(r'\bfun\s+(?:<[^>\n]+>\s*)?(?:[\w.<>?,]+\.)?([A-Za-z_]\w*)\s*\(')
JFUN = re.compile(r'^\s*(?:(?:public|private|protected|static|final|synchronized|abstract|default)\s+)+(?:[\w<>\[\].?,]+\s+)?([A-Za-z_]\w*)\s*\(', re.M)
TYPES = re.compile(r'\b(?:class|interface|object|enum\s+class|record|annotation\s+class)\s+([A-Za-z_]\w*)')
CALL = re.compile(r'(?<![\w$])([A-Za-z_]\w*(?:(?:\?\.|\.)[A-Za-z_]\w*)*)\s*(?:<[^\n;{}()<>]*>\s*)?\(')
TRAIL = re.compile(r'(?<![\w$])([A-Za-z_]\w*(?:(?:\?\.|\.)[A-Za-z_]\w*)*)\s*\{')
REFERENCE = re.compile(r'(?:(?:[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)?)::([A-Za-z_]\w*)')
KEYWORDS = set("if else when for while do try catch finally return throw fun class interface object constructor init get set in is as super this synchronized switch case new record import package by with".split())

def git_paths():
    return sorted(set(subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")) - {""} | {OUT})

def masked(src):
    return MASK.sub(lambda m: re.sub(r"[^\n]", " ", m.group()), src)

def line_at(src, pos):
    return src.count("\n", 0, pos) + 1

def add(out, name, line):
    out.setdefault(name, []).append(line)

def source_inventory(path, content):
    declarations, calls = {}, {}
    imports, refs = [], []
    suffix = Path(path).suffix
    if suffix in (".kt", ".kts", ".java"):
        src = masked(content)
        matches = list((JFUN if suffix == ".java" else KFUN).finditer(src)) + list(TYPES.finditer(src))
        for m in matches:
            add(declarations, m.group(1), line_at(src, m.start(1)))
        declaration_positions = {m.start(1) for m in matches}
        imports = re.findall(r"^\s*import\s+([^\n;]+)", content, re.M)
        for pattern in (CALL, TRAIL):
            for m in pattern.finditer(src):
                token = m.group(1)
                if token.rsplit(".", 1)[-1] in KEYWORDS or m.start(1) in declaration_positions:
                    continue
                add(calls, token, line_at(src, m.start(1)))
        # Retain callable references passed through Compose callbacks,
        # ViewModel actions, comparators and Java method references.
        for m in REFERENCE.finditer(src):
            add(calls, m.group(0), line_at(src, m.start()))
    elif suffix == ".py":
        try:
            tree = ast.parse(content)
        except SyntaxError:
            refs.append("Python AST parse failed; inspect manually.")
        else:
            for node in ast.walk(tree):
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                    add(declarations, node.name, node.lineno)
                if isinstance(node, ast.Call):
                    add(calls, ast.unparse(node.func), node.lineno)
                if isinstance(node, (ast.Import, ast.ImportFrom)):
                    imports.append(ast.unparse(node))
    elif suffix in (".sh", ".ps1", ".yml", ".yaml", ".xml"):
        for i, line in enumerate(content.splitlines(), 1):
            stripped = line.strip()
            if not stripped or stripped.startswith(("#", "<!--")):
                continue
            if suffix in (".sh", ".ps1"):
                m = re.match(r"(?:function\s+)?([\w-]+)\s*\(\)\s*\{|function\s+([\w-]+)", stripped)
                if m:
                    add(declarations, m.group(1) or m.group(2), i)
                # Record exact command-line location, not shell parser resolution.
                refs.append(f"L{i}: {stripped[:160].rstrip()}")
            elif suffix in (".yml", ".yaml"):
                if re.search(r"\b(run:|uses:|workflow_dispatch:|branches:)|\b(gradle|python3|bash|adb)\b", stripped):
                    refs.append(f"L{i}: {stripped[:160].rstrip()}")
            elif re.search(r"<(?:activity|application|service|receiver|provider|uses-permission|include|exclude|path|intent-filter)", stripped):
                refs.append(f"L{i}: {stripped[:160].rstrip()}")
    return declarations, calls, imports, refs

def main():
    paths = git_paths()
    records = {}
    owners = collections.defaultdict(set)
    for path in paths:
        if path == OUT:
            continue
        file = ROOT / path
        raw = file.read_bytes()
        try:
            content = raw.decode("utf-8")
        except UnicodeDecodeError:
            content = ""
        declarations, calls, imports, refs = source_inventory(path, content)
        records[path] = (len(raw), hashlib.sha256(raw).hexdigest(), declarations, calls, imports, refs)
        for name in declarations:
            owners[name].add(path)
    lines = ["# Repository file, declaration and call-site inventory", "",
             "Generated by `python3 tools/code_inventory.py`. This is a lexical/AST index, not definitive Kotlin/Java name resolution or a proof of correctness.",
             "Kotlin/Java: callable-like tokens (including trailing lambdas and callable references), declaration names and source line locations. Overloads, extension methods, string templates, target resolution, generated Room/Compose calls, implicit operators, dynamic dispatch and reflection need compiler/runtime inspection. Python uses AST; shell/YAML/XML list relevant source lines. Name-only candidate owners may be false positives. No final release certification.", "",
             f"Tracked paths: {len(paths)} (includes this generated document). Analyzed records: {len(records)}.",
             f"Declaration sites: {sum(sum(map(len,r[2].values())) for r in records.values())}. Call-like sites: {sum(sum(map(len,r[3].values())) for r in records.values())}.", "",
             "## Path index", ""]
    ids = {path: i for i,path in enumerate(paths,1)}
    for path in paths:
        lines.append(f"- F{ids[path]:03d}: `{path}`")
    for path, (size, digest, declarations, calls, imports, refs) in records.items():
        lines += ["", f"## F{ids[path]:03d} — `{path}`", "",
                  f"{size:,} bytes; SHA-256 `{digest}`."]
        if imports:
            lines += ["", "Imports: " + "; ".join("`"+x+"`" for x in imports)]
        if declarations:
            lines += ["", "Declarations: " + "; ".join(f"`{name}` ({','.join(map(str,sorted(set(loc))) )})" for name,loc in sorted(declarations.items()))]
        if calls:
            lines += ["", "| Call-like token | Lines | Internal name candidates |", "|---|---|---|"]
            for name,loc in sorted(calls.items()):
                leaf = name.rsplit("::",1)[-1].rsplit(".",1)[-1]
                target = ", ".join(f"F{ids[p]:03d}" for p in sorted(owners.get(leaf,set())))
                escaped = name.replace("|","\\|").replace("`","'")
                lines.append(f"| `{escaped}` | {', '.join(map(str,sorted(set(loc))))} | {target or 'External/unresolved'} |")
        if refs:
            lines += ["", "Shell/workflow/manifest references:"] + ["- "+x.replace("`","'") for x in refs]
        if not (declarations or calls or refs):
            lines += ["", "No indexed executable declarations/calls (resource, text or data file)."]
    (ROOT / OUT).write_text("\n".join(lines)+"\n", encoding="utf-8")
    print(f"Inventory: {len(paths)} paths, {len(lines)} report lines; {OUT}")

if __name__ == "__main__":
    main()

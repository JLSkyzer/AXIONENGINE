#!/usr/bin/env python3
"""CAP-52 — garde de compatibilité binaire d'`axion-api` (ADR-162 D11).

Le dépôt note un commit de référence dans `java/axion-api/api-reference.txt`. Ce script reconstruit son `axion-api`
dans une copie de travail détachée, puis lance `:axion-api:apiCompat` (japicmp) : tout élément qui n'est pas
`@Experimental` et qui rompt la compatibilité, binaire ou source — une méthode sans corps ajoutée à une interface
qu'un addon implémente, par exemple —, fait échouer. La référence ne change qu'exprès, quand une rupture est
acceptée ; à la première release, elle devient cette release.

Usage : python tools/ci/api_compat.py
Il demande l'historique git jusqu'au commit de référence et un JDK 17 (`JAVA_HOME`).
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
REFERENCE = REPO / "java" / "axion-api" / "api-reference.txt"
WORK = REPO / "target" / "api-reference"


def gradlew(root: Path) -> str:
    return str(root / ("gradlew.bat" if os.name == "nt" else "gradlew"))


def reference_commit() -> str:
    lines = [line.strip() for line in REFERENCE.read_text(encoding="utf-8").splitlines()]
    commits = [line for line in lines if line and not line.startswith("#")]
    if len(commits) != 1:
        sys.exit(f"{REFERENCE} : une seule ligne hors commentaires, le commit de référence")
    return commits[0]


def run(command: list[str], cwd: Path) -> None:
    print("$", " ".join(command), flush=True)
    result = subprocess.run(command, cwd=cwd)
    if result.returncode != 0:
        sys.exit(result.returncode)


def reference_jar(root: Path) -> Path:
    jars = [jar for jar in (root / "java" / "axion-api" / "build" / "libs").glob("axion-api-*.jar")
            if not jar.stem.endswith(("-sources", "-javadoc"))]
    if len(jars) != 1:
        sys.exit(f"un JAR d'axion-api attendu au commit de référence, trouvé : {jars}")
    return jars[0]


def main() -> None:
    commit = reference_commit()
    tree = WORK / commit[:12]
    if tree.exists():
        subprocess.run(["git", "worktree", "remove", "--force", str(tree)], cwd=REPO)
        shutil.rmtree(tree, ignore_errors=True)
    WORK.mkdir(parents=True, exist_ok=True)
    run(["git", "worktree", "add", "--force", "--detach", str(tree), commit], REPO)
    try:
        run([gradlew(tree), ":axion-api:jar", "--no-daemon", "-q"], tree)
        old = WORK / f"axion-api-{commit[:12]}.jar"
        shutil.copyfile(reference_jar(tree), old)
    finally:
        subprocess.run(["git", "worktree", "remove", "--force", str(tree)], cwd=REPO)
    run([gradlew(REPO), ":axion-api:apiCompat", f"-Paxion.apiReference={old}", "--no-daemon"], REPO)
    print(f"axion-api compatible avec {commit[:12]}")


if __name__ == "__main__":
    main()

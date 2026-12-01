"""Prepare a new workspace for the three lesson 31 agents."""

import argparse
from pathlib import Path
from shutil import copyfile, copytree


def prepare(workspace):
    source = Path(__file__).resolve().parent
    workspace.mkdir()
    for agent in ("daily-tech-digest", "github-daily"):
        copytree(source / "agents" / agent, workspace / "agents" / agent)
    copytree(source / "skills", workspace / "skills")
    bindings = workspace / "agents" / "daily-tech-digest" / "skills"
    bindings.mkdir()
    (bindings / "digest-format").symlink_to(
        Path("..", "..", "..", "skills", "digest-format"), target_is_directory=True
    )
    for name in ("application.yaml", "mcp_servers.yaml"):
        copyfile(source / f"{name}.example", workspace / name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path, help="a new directory")
    prepare(parser.parse_args().workspace)

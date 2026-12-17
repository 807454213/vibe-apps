"""Bounded driver for the explicitly isolated Android QA instrumentation; no installation or real-app reset."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

PACKAGE = "local.reply.assistant.qa"
RUNNER = PACKAGE + ".test/local.reply.assistant.DeviceVerificationRunner"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--report", required=True, type=Path)
    args = parser.parse_args()
    command = [args.adb, "-s", args.serial]
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    installed = subprocess.run(command + ["shell", "pm", "list", "instrumentation", PACKAGE], capture_output=True, text=True, timeout=10, creationflags=flags)
    expected = "instrumentation:" + RUNNER + " (target=" + PACKAGE + ")"
    if installed.returncode or expected not in installed.stdout.splitlines():
        raise SystemExit("Expected isolated QA runner is not installed")
    args.report.parent.mkdir(parents=True, exist_ok=True)
    result = {"scope": "isolated_qa_package_and_local_mock", "host_timeout": False}
    with args.report.open("x", encoding="utf-8") as report, args.report.with_suffix(".log").open("x", encoding="utf-8") as log:
        process = subprocess.Popen(command + ["shell", "am", "instrument", "-w", "-r", RUNNER], stdout=log, stderr=subprocess.STDOUT, creationflags=flags)
        try:
            process.wait(timeout=120)
        except subprocess.TimeoutExpired:
            result["host_timeout"] = True
            subprocess.run(command + ["shell", "am", "force-stop", PACKAGE], timeout=10, capture_output=True, creationflags=flags)
            process.kill()
            process.wait(timeout=5)
        log.flush()
        for line in args.report.with_suffix(".log").read_text(encoding="utf-8", errors="replace").splitlines():
            if not line.startswith("INSTRUMENTATION_RESULT: "):
                continue
            key, separator, value = line.removeprefix("INSTRUMENTATION_RESULT: ").partition("=")
            if separator:
                result[key] = value == "true" if value in ("true", "false") else value
        result["successful"] = result.get("status") == "passed" and not result["host_timeout"]
        json.dump(result, report, ensure_ascii=False, indent=2)
    print(json.dumps(result, ensure_ascii=True))
    return 0 if result["successful"] else 1


if __name__ == "__main__":
    sys.exit(main())

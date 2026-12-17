"""Copy the established Android prompts into the server contract; JVM tests verify parity."""
import json
import re
from pathlib import Path

root = Path(__file__).resolve().parent.parent
source = root / "app/src/main/java/local/reply/assistant"


def strings(value):
    return [json.loads(s) for s in re.findall(r'"(?:\\.|[^"\\])*"', value)]


provider = (source / "DoubaoProvider.kt").read_text(encoding="utf-8")
guide = (source / "SpeakerGuide.kt").read_text(encoding="utf-8")
parts = strings(provider.split("val prompt =", 1)[1].split("val task =", 1)[0])
instructions = [s for s in strings(guide.split("fun instruction", 1)[1].split("const val RULES", 1)[0]) if s]
private = "".join(strings(guide.split("const val RULES =", 1)[1].split("fun rules", 1)[0]))
unknown = strings(guide.split("fun rules", 1)[1].split("private const val GROUP_COMMON", 1)[0])[0]
group_common = "".join(strings(guide.split("private const val GROUP_COMMON =", 1)[1].split("private const val GROUP_RULES", 1)[0]))
group = strings(guide.split("private const val GROUP_RULES =", 1)[1])[0] + group_common
contract = {}
for app in ("com.tencent.mm", "com.tencent.mobileqq", "com.hpbr.bosszhipin", "other"):
    for kind in ("PRIVATE", "GROUP", "UNKNOWN"):
        if app == "other":
            instruction = instructions[5]
        else:
            instruction = instructions[0] if kind == "GROUP" else instructions[1] + (instructions[2] if kind == "UNKNOWN" else "")
            instruction += instructions[3] + instructions[4]
        rules = private if kind == "PRIVATE" else group if kind == "GROUP" else unknown + group_common
        contract[app + ":" + kind] = parts[0] + instruction + rules + "".join(parts[1:])
(root / "service/prompt-contract.json").write_text(json.dumps(contract, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("Wrote 12 prompt variants; run the JVM parity test before shipping.")

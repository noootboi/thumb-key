"""
Checks the emulator test's results.json and fails if anything isn't as it should be, so only a
build that passed every check is released for the phone to update to.
"""

import json
import sys

results = json.load(open(sys.argv[1]))
problems = []


def expect(name, what, got, want):
    if got != want:
        problems.append(f"{name}: {what} was {got!r}, expected {want!r}")


by_name = {r["scenario"][0]: r for r in results}
for letter in "ABCDEFGHIJK":
    if letter not in by_name:
        problems.append(f"scenario {letter} missing")

for r in results:
    name = r["scenario"]
    expect(name, "crashes", r.get("crashes"), [])
    expect(name, "not-responding boxes", r.get("not_responding_boxes"), [])
    if "thumbkey_shown" in r:
        expect(name, "keyboard shown", r["thumbkey_shown"], True)
    fields = r.get("fields")
    if name[0] in "FG":
        if not fields:
            problems.append(f"{name}: no text box results")
            continue
        for case in ["no-suggestions-flag", "no-learning-flag", "short-message"]:
            expect(name, case, fields.get(case, {}).get("text"), "quick ")
        password = fields.get("password", {}).get("text") or ""
        if "quick" in password or not password:
            problems.append(f"{name}: password box was {password!r}")
        pm = fields.get("password_manager", {})
        filled = pm.get("text_after_second_press") or pm.get("text_after_tap")
        expect(name, "login filled", filled, "quikc")
        expect(name, "login after space", pm.get("text_after_space"), "quikc ")
    if name[0] == "G":
        flags = " ".join(r.get("upgrade", {}).get("flags") or ["?"])
        if "DEBUGGABLE" in flags or flags == "?":
            problems.append(f"{name}: phone build flags {flags!r}")
    if name[0] in "CHJ":
        ac = r.get("autocorrect") or {}
        expect(name, "split word", ac.get("after_helloiworld_space"), "hello world ")
        expect(name, "typo", ac.get("after_quikc_space"), "hello world quick ")
        expect(name, "longer form", ac.get("after_tapping_middle_ending"), "hello world quickly ")
    if name[0] in "ABCHIJ":
        layouts = [x[0] if isinstance(x, list) else x for x in r.get("layouts_after_switch") or []]
        want = [187, 229, 230] if name[0] == "I" else [21, 74, 187]
        if sorted(layouts) != want:
            problems.append(f"{name}: layouts after switching were {layouts!r}")

    if name[0] in "BCHIJKE":
        # The pop-up on first open leads with the fork's version and its newest changes
        cl = r.get("changelog") or {}
        expect(name, "update pop-up with the fork's notes", (cl.get("fork_title"), cl.get("fork_notes")), (True, True))
    if name[0] == "J":
        expect(name, "number row", (r.get("autocorrect") or {}).get("after_number_row"), "hello world quickly 50")
    if name[0] == "K":
        expect(name, "keyboard shown", r.get("thumbkey_shown"), True)
        # One number row across the screen in the dual position, with every digit reachable
        typed = (r.get("autocorrect") or {}).get("after_number_row") or ""
        if not typed.endswith("50"):
            problems.append(f"{name}: number row typed {typed!r}, expected it to end in '50'")
    if name[0] == "I":
        # Only Center and Right are chosen, so from Right it goes back to Center, not on to Dual
        expect(name, "positions after moving", r.get("positions_after_move"), [1, 0])

if problems:
    print("Checks failed:")
    print("\n".join(problems))
    sys.exit(1)
print(f"All checks passed for {len(results)} scenarios")

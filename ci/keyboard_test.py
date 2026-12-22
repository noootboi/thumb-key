"""
Drives the keyboard on an Android emulator, for the fork's CI.

For each scenario it installs an APK, restores a settings database, turns the
keyboard on, opens the app's own test text field, and saves screenshots, the
keyboard window's size, the layout before and after a layout-switch swipe, and
logcat. Results go to the folder given as the first argument.
"""

import io
import json
import os
import re
import sqlite3
import subprocess
import sys
import time
import zipfile

PKG = "com.dessalines.thumbkey.debug"
IME = f"{PKG}/com.dessalines.thumbkey.IMEService"
OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)


def adb(*args, check=False, binary=False, timeout=180):
    # A command that hangs, as on an emulator that stopped answering, fails instead of
    # holding up the whole test
    try:
        r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        print(f"adb {args[:2]} timed out", flush=True)
        if check:
            raise
        return b"" if binary else ""
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args}: {r.stderr.decode(errors='replace')}")
    return r.stdout if binary else r.stdout.decode(errors="replace")


def sh(cmd):
    return adb("shell", cmd)


def shot(name):
    with open(os.path.join(OUT, name + ".png"), "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))


def save(name, text):
    with open(os.path.join(OUT, name), "w") as f:
        f.write(text)


def density():
    m = re.search(r"(\d+)", sh("wm density").splitlines()[-1])
    return int(m.group(1)) / 160.0


def screen_size():
    m = re.search(r"(\d+)x(\d+)", sh("wm size").splitlines()[-1])
    return int(m.group(1)), int(m.group(2))


def ime_frame():
    text = sh("dumpsys window windows")
    blocks = re.split(r"\n  Window #\d+ ", text)
    for b in blocks:
        if "InputMethod" in b.split("\n", 1)[0]:
            m = re.search(r"\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", b) or re.search(
                r"mFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", b
            )
            if m:
                return [int(x) for x in m.groups()], b
            return None, b
    return None, ""


def touchable_top():
    # The IME's insets: the top of the area it covers, reported by the framework
    text = sh("dumpsys input_method")
    return text


CHANGELOG = {}
# The first change listed under the newest version in the fork's notes: the pop-up on a fresh
# install always shows it
_notes = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "FORK_RELEASES.md")).read()
NEWEST_NOTE = re.search(r"(?m)^## .*\n\n- (.{1,30})", _notes).group(1)


def find_edit_text():
    for _ in range(10):
        sh("uiautomator dump /sdcard/ui.xml")
        xml = sh("cat /sdcard/ui.xml")
        # Let a system app that's slow to answer carry on, rather than block the screen
        a = re.search(r'text="Wait"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if a:
            x1, y1, x2, y2 = map(int, a.groups())
            sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(2)
            continue
        # Close the "What's changed" dialog that shows on first launch, noting whether it led
        # with the fork's own notes: the version and what changed
        d = re.search(r'text="Done"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if d:
            CHANGELOG["seen"] = True
            CHANGELOG["fork_title"] = bool(re.search(r"Thumb-Key \(Fork\) 6\.1\.0-fork\.\d+", xml))
            CHANGELOG["fork_notes"] = NEWEST_NOTE in xml
            shot(f"{CHANGELOG['name']}-0-changelog")
            x1, y1, x2, y2 = map(int, d.groups())
            sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(1)
            continue
        m = re.search(r'class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            return (x1 + x2) // 2, (y1 + y2) // 2
        w, h = screen_size()
        sh(f"input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.3)} 300")
        time.sleep(1)
    return None


def field_text():
    xml = ""
    for _ in range(3):
        sh("rm -f /sdcard/ui.xml")
        sh("uiautomator dump /sdcard/ui.xml")
        xml = sh("cat /sdcard/ui.xml")
        if "EditText" in xml:
            break
        time.sleep(2)
    m = re.search(r'text="([^"]*)"[^>]*class="android.widget.EditText"', xml) or re.search(
        r'class="android.widget.EditText"[^>]*text="([^"]*)"', xml
    )
    return m.group(1) if m else None


def read_layout():
    # Copies the settings database out of the app and reads the current layout
    tmp = os.path.join(OUT, "_db")
    os.makedirs(tmp, exist_ok=True)
    for suffix in ["", "-wal", "-shm"]:
        data = adb("exec-out", "run-as", PKG, "cat", f"databases/thumbkey{suffix}", binary=True)
        path = os.path.join(tmp, "thumbkey" + suffix)
        if data and not data.startswith(b"cat:"):
            with open(path, "wb") as f:
                f.write(data)
        elif os.path.exists(path):
            os.remove(path)
    try:
        c = sqlite3.connect(os.path.join(tmp, "thumbkey"))
        row = c.execute(
            "select keyboard_layout, keyboard_layouts, key_width_v18, key_height_v18, auto_size_keys, position from AppSettings"
        ).fetchone()
        c.close()
        return row
    except Exception as e:
        return f"error: {e}"


# A setup that exercises manual, non-square key sizes, a push-up gap and three
# layouts to switch between (ENThumbKeySymbols, ENThumbKeyWordsSymbolsDual,
# ENThumbKeyCompose), instead of the defaults' auto-sized keys and one layout
CUSTOM = {
    "auto_size_keys": 0,
    "non_square_keys": 1,
    "key_width_v18": 46,
    "key_height_v18": 36,
    "pushup_size": 100,
    "keyboard_layouts": "21, 187, 74",
    "keyboard_layout": 187,
    "show_toast_on_layout_switch": 1,
}


def apply_custom_settings(values=None):
    # Starts the app once so it makes its settings database, then edits it. A slow emulator can
    # take a while to start it, so it waits for the database, and starts the app again if needed
    for attempt in range(3):
        sh(f"am start -W -n {PKG}/com.dessalines.thumbkey.MainActivity")
        for _ in range(30):
            if "thumbkey" in sh(f"run-as {PKG} ls databases").split():
                break
            time.sleep(2)
        else:
            sh(f"am force-stop {PKG}")
            continue
        break
    else:
        raise RuntimeError("the app didn't make its settings database")
    time.sleep(2)
    sh(f"am force-stop {PKG}")
    tmp = os.path.join(OUT, "_db")
    os.makedirs(tmp, exist_ok=True)
    path = os.path.join(tmp, "thumbkey")
    for suffix in ["", "-wal", "-shm"]:
        data = adb("exec-out", "run-as", PKG, "cat", f"databases/thumbkey{suffix}", binary=True)
        p = path + suffix
        if data and not data.startswith(b"cat:"):
            with open(p, "wb") as f:
                f.write(data)
        elif os.path.exists(p):
            os.remove(p)
    c = sqlite3.connect(path)
    values = values or CUSTOM
    sets = ", ".join(f"{k} = ?" for k in values)
    c.execute(f"update AppSettings set {sets}", list(values.values()))
    c.commit()
    c.execute("pragma wal_checkpoint(TRUNCATE)")
    c.execute("pragma journal_mode=DELETE")
    c.close()
    adb("push", path, "/data/local/tmp/thumbkey", check=True)
    sh("chmod 644 /data/local/tmp/thumbkey")
    sh(f"run-as {PKG} cp /data/local/tmp/thumbkey databases/thumbkey")
    sh(f"run-as {PKG} rm -f databases/thumbkey-wal databases/thumbkey-shm")


FIELD_PKG = "com.thumbkeytest.fields"

# Text boxes set up like other apps' message boxes: (name, inputType, imeOptions, should correct)
FIELD_CASES = [
    # Multi-line message box that asks for no suggestions, as some apps' message and comment boxes do
    ("no-suggestions-flag", 0x1 | 0x4000 | 0x20000 | 0x80000, 0x0, True),
    # Message box that asks for no personalised learning: corrects, but learns nothing
    ("no-learning-flag", 0x1 | 0x4000 | 0x8000 | 0x20000, 0x1000000, True),
    # Short-message box with nothing special
    ("short-message", 0x1 | 0x40 | 0x4000 | 0x20000, 0x0, True),
    # Password box: no suggestions or corrections
    ("password", 0x81, 0x0, False),
]


def field_cases(name):
    """Types a typo and a space in each kind of text box, with the keyboard's own space bar."""
    out = {}
    d0 = density()
    key_h = CUSTOM["key_height_v18"] * d0
    for case, input_type, ime_options, _ in FIELD_CASES:
        sh(f"am force-stop {FIELD_PKG}")
        sh(f"am start -W -n {FIELD_PKG}/.MainActivity --ei inputType {input_type} --ei imeOptions {ime_options}")
        time.sleep(3)
        pos = find_edit_text()
        if pos is None:
            out[case] = {"error": "no field"}
            continue
        sh(f"input tap {pos[0]} {pos[1]}")
        time.sleep(3)
        frame, block = ime_frame()
        for _ in range(3):
            # Another keyboard can open first, before Android has switched to this one
            if f"package={PKG}" in block:
                break
            sh("input keyevent KEYCODE_BACK")
            sh(f"ime set {IME}")
            time.sleep(3)
            sh(f"input tap {pos[0]} {pos[1]}")
            time.sleep(3)
            frame, block = ime_frame()
        if f"package={PKG}" not in block or not frame:
            out[case] = {"error": "Thumbkey not shown"}
            shot(f"{name}-field-{case}")
            continue
        w0, _ = screen_size()
        space = (w0 // 2, int(frame[1] + BAR['height'] * d0 + 3.5 * key_h))
        sh("input text quikc")
        time.sleep(1)
        shot(f"{name}-field-{case}-typed")
        sh(f"input tap {space[0]} {space[1]}")
        time.sleep(2)
        shot(f"{name}-field-{case}-after-space")
        out[case] = {"text": field_text(), "frame": frame}
    if AUTOFILL_APK:
        out["password_manager"] = password_manager_case(name, d0)
    log = adb("logcat", "-d", "-s", "ThumbkeyPredictions")
    out["field_log"] = [line for line in log.splitlines() if "Field in" in line or "chips" in line][-12:]
    return out


AUTOFILL_APK = None
AUTOFILL_SERVICE = "com.thumbkeytest.autofill/.FakeAutofillService"


def password_manager_case(name, d0):
    """A stand-in password manager offers a login; the keyboard should show it and a tap fills it."""
    result = {}
    adb("install", "-r", "-t", AUTOFILL_APK, check=True)
    sh(f"settings put secure autofill_service {AUTOFILL_SERVICE}")
    sh("cmd autofill set log_level verbose")
    time.sleep(2)
    result["service"] = sh("settings get secure autofill_service").strip()
    sh(f"am force-stop {FIELD_PKG}")
    # A plain text box, as a username box would be
    sh(f"am start -W -n {FIELD_PKG}/.MainActivity --ei inputType 1 --ei imeOptions 0")
    time.sleep(3)
    pos = find_edit_text()
    if pos is None:
        result["error"] = "no field"
        return result
    sh(f"input tap {pos[0]} {pos[1]}")
    time.sleep(4)
    frame, block = ime_frame()
    for _ in range(3):
        if f"package={PKG}" in block:
            break
        sh("input keyevent KEYCODE_BACK")
        sh(f"ime set {IME}")
        time.sleep(3)
        sh(f"input tap {pos[0]} {pos[1]}")
        time.sleep(4)
        frame, block = ime_frame()
    shot(f"{name}-password-manager-chip")
    result["frame"] = frame
    if not frame:
        result["error"] = "no keyboard"
        return result
    # The first chip starts at the left of the row, which is as wide as the keyboard: five
    # columns of keys, centred on the screen (the IME window itself spans the whole width)
    # (or, stretched, out to the screen's edges)
    w0, _ = screen_size()
    left = (w0 / 2 - 2.5 * CUSTOM["key_width_v18"] * d0) * (1 - BAR["width"] / 100)
    result["chip_tap"] = [int(left + 30 * d0), int(frame[1] + BAR["height"] / 2 * d0)]
    sh(f"input tap {result['chip_tap'][0]} {result['chip_tap'][1]}")
    time.sleep(3)
    shot(f"{name}-password-manager-filled")
    result["text_after_tap"] = field_text()
    if result["text_after_tap"] != "quikc":
        # A slower press, in case a quick tap doesn't reach the password manager's chip
        x, y = result["chip_tap"]
        sh(f"input motionevent DOWN {x} {y}")
        time.sleep(0.15)
        sh(f"input motionevent UP {x} {y}")
        time.sleep(3)
        shot(f"{name}-password-manager-filled-2")
        result["text_after_second_press"] = field_text()
    if "quikc" in (result.get("text_after_second_press") or result["text_after_tap"] or ""):
        # A space after a filled login: the username must stay as the password manager put it
        space = (w0 // 2, int(frame[1] + BAR['height'] * d0 + 3.5 * CUSTOM["key_height_v18"] * d0))
        sh(f"input tap {space[0]} {space[1]}")
        time.sleep(2)
        result["text_after_space"] = field_text()
        shot(f"{name}-password-manager-after-space")
    save(f"{name}-autofill-logcat.txt", adb("logcat", "-d", "-s", "AutofillSession", "AutofillManager",
                                           "AutofillManagerService", "AutofillInlineSuggestionsRequestSession",
                                           "InlineSuggestionSession", "RemoteInlineSuggestionUi", "FakeAutofill"))
    save(f"{name}-autofill-dumpsys.txt", sh("dumpsys autofill"))
    result["service_log"] = [
        line for line in adb("logcat", "-d", "-s", "FakeAutofill").splitlines() if "FakeAutofill" in line
    ][-6:]
    sh("settings delete secure autofill_service")
    return result


# The suggestion row's height (dp) and width (0 = keyboard's width, 100 = screen's edges) in the
# scenario that's running, as set in its settings
BAR = {"height": 32, "width": 100}


# The number row's height, as a share of a key's height (NumberRow.HEIGHT in the app)
NUMBER_ROW_HEIGHT = 0.6


def run(
    name,
    apk,
    custom,
    suggestions,
    fields=False,
    upgrade_to=None,
    bar=None,
    layouts=None,
    cycle=None,
    numrow=False,
    position=0,
    shortcut=False,
    side=0,
):
    print(f"== {name}", flush=True)
    result = {"scenario": name}
    # The usual three layouts, or others in their place for this scenario
    CUSTOM.update({"keyboard_layouts": "21, 187, 74", "keyboard_layout": 187, "position": position})
    if position:
        result["position_set"] = position
    if layouts:
        CUSTOM.update({"keyboard_layouts": ", ".join(str(x) for x in layouts), "keyboard_layout": layouts[0]})
        result["layouts_set"] = list(layouts)
    BAR.update({"height": 32, "width": 35})
    if bar:
        BAR.update(bar)
        result["bar_settings"] = dict(BAR)
    adb("uninstall", PKG)
    adb("install", "-r", "-t", apk, check=True)
    if custom:
        try:
            apply_custom_settings()
        except Exception as e:
            result["error"] = f"settings: {e}"
            return result
    if suggestions is not None:
        prefs = (
            "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
            f'    <boolean name="enabled" value="{"true" if suggestions else "false"}" />\n'
            + (f'    <int name="bar_height" value="{bar["height"]}" />\n' if bar and "height" in bar else "")
            + (f'    <int name="bar_width_normal" value="{bar["width"]}" />\n' if bar and "width" in bar else "")
            + (f'    <int name="bar_count_normal" value="{bar["count"]}" />\n' if bar and "count" in bar else "")
            + (f'    <int name="bar_font" value="{bar["font"]}" />\n' if bar and "font" in bar else "")
            + "</map>\n"
        )
        local = os.path.join(OUT, "_prefs.xml")
        with open(local, "w") as f:
            f.write(prefs)
        adb("push", local, "/data/local/tmp/predictions.xml", check=True)
        sh("chmod 644 /data/local/tmp/predictions.xml")
        sh(f"run-as {PKG} mkdir -p shared_prefs")
        sh(f"run-as {PKG} cp /data/local/tmp/predictions.xml shared_prefs/predictions.xml")
    if shortcut:
        # A text shortcut, saved where the fork keeps learned words, as the settings would
        learned = "# Thumbkey learned words v1\ns\taddr\t1 Main St\n"
        local = os.path.join(OUT, "_learned.txt")
        with open(local, "w") as f:
            f.write(learned)
        adb("push", local, "/data/local/tmp/learned_words.txt", check=True)
        sh("chmod 644 /data/local/tmp/learned_words.txt")
        sh(f"run-as {PKG} mkdir -p files/learned")
        sh(f"run-as {PKG} cp /data/local/tmp/learned_words.txt files/learned/learned_words.txt")
    if cycle or numrow is not None:
        # The positions that the move key may cycle through, and the number row (on by default)
        fork_prefs = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
        if cycle:
            items = "".join(f"<string>{p}</string>" for p in cycle)
            fork_prefs += f'    <set name="cycle_positions">{items}</set>\n'
            result["cycle_positions"] = list(cycle)
        if numrow is not None:
            fork_prefs += f'    <boolean name="number_row" value="{"true" if numrow else "false"}" />\n'
            result["number_row"] = numrow
        if side:
            fork_prefs += f'    <int name="side_offset" value="{side}" />\n'
            result["side_offset"] = side
        fork_prefs += "</map>\n"
        local = os.path.join(OUT, "_fork_prefs.xml")
        with open(local, "w") as f:
            f.write(fork_prefs)
        adb("push", local, "/data/local/tmp/fork_settings.xml", check=True)
        sh("chmod 644 /data/local/tmp/fork_settings.xml")
        sh(f"run-as {PKG} mkdir -p shared_prefs")
        sh(f"run-as {PKG} cp /data/local/tmp/fork_settings.xml shared_prefs/fork_settings.xml")
    if upgrade_to:
        # The build for the phone, installed over the debuggable one as an update: it must keep
        # the settings and must not let anything read its private files over USB
        adb("install", "-r", upgrade_to, check=True)
        result["upgrade"] = {
            "version": re.findall(r"versionName=(.*)", sh(f"dumpsys package {PKG}"))[:1],
            "flags": re.findall(r"pkgFlags=\[(.*?)\]", sh(f"dumpsys package {PKG}"))[:1],
            "run_as": sh(f"run-as {PKG} ls").strip(),
        }
    out = sh(f"ime enable {IME}") + sh(f"ime set {IME}")
    if IME not in sh("ime list -s"):
        # Falls back to the settings the IME commands would change
        time.sleep(3)
        current = sh("settings get secure enabled_input_methods").strip()
        sh(f"settings put secure enabled_input_methods '{current}:{IME}'")
        sh(f"settings put secure default_input_method {IME}")
        out += sh(f"ime enable {IME}") + sh(f"ime set {IME}")
    out += "\nenabled: " + sh("ime list -s") + "\ndefault: " + sh("settings get secure default_input_method")
    save(f"{name}-ime-setup.txt", out)
    adb("logcat", "-c")
    if fields:
        result["fields"] = field_cases(name)
        crashes = re.findall(r"FATAL EXCEPTION.*?(?=\n\S|\Z)", adb("logcat", "-d", "-b", "crash"), re.S)
        result["crashes"] = crashes[:3]
        result["not_responding_boxes"] = anr_windows()
        return result
    sh(f"am start -W -n {PKG}/com.dessalines.thumbkey.MainActivity")
    time.sleep(4)
    shot(f"{name}-0-app")
    result["layout_at_start"] = read_layout()
    CHANGELOG.clear()
    CHANGELOG["name"] = name
    pos = find_edit_text()
    result["changelog"] = {k: v for k, v in CHANGELOG.items() if k != "name"}
    result["edit_text"] = pos
    if pos is None:
        shot(f"{name}-0-no-field")
        save(f"{name}-logcat.txt", adb("logcat", "-d"))
        return result
    sh(f"input tap {pos[0]} {pos[1]}")
    time.sleep(3)
    frame, block = ime_frame()
    for _ in range(3):
        # Another keyboard can open first, before Android has switched to this one
        if f"package={PKG}" in block:
            break
        sh("input keyevent KEYCODE_BACK")
        sh(f"ime set {IME}")
        time.sleep(3)
        sh(f"input tap {pos[0]} {pos[1]}")
        time.sleep(3)
        frame, block = ime_frame()
    result["thumbkey_shown"] = f"package={PKG}" in block
    shot(f"{name}-1-keyboard")
    result["ime_frame"] = frame
    save(f"{name}-ime-window.txt", block)
    save(f"{name}-input-method.txt", touchable_top())

    # Text typed into the field, so the suggestion bar has something to show
    sh("input text teh")
    time.sleep(2)
    shot(f"{name}-2-typed")

    if frame and custom and suggestions:
        # Autocorrect, typed with the keyboard's own space bar: a missed space typed as an I,
        # then a typo and the longer forms the bar offers after it
        d0 = density()
        w0, _ = screen_size()
        key_h = CUSTOM["key_height_v18"] * d0
        # The number row, when it's on, sits between the suggestion row and the keys
        numrow_h = NUMBER_ROW_HEIGHT * key_h if numrow else 0
        bar = BAR['height'] * d0 + numrow_h
        space = (w0 // 2, int(frame[1] + bar + 3.5 * key_h))
        middle = (w0 // 2, int(frame[1] + BAR['height'] * d0 / 2))
        checks = {}
        sh("input keyevent KEYCODE_MOVE_END")
        for _ in range(6):
            sh("input keyevent KEYCODE_DEL")
        sh("input text helloiworld")
        time.sleep(1)
        sh(f"input tap {space[0]} {space[1]}")
        time.sleep(2)
        checks["after_helloiworld_space"] = field_text()
        shot(f"{name}-2b-split")
        sh("input text quikc")
        time.sleep(1)
        sh(f"input tap {space[0]} {space[1]}")
        time.sleep(2)
        checks["after_quikc_space"] = field_text()
        shot(f"{name}-2c-endings")
        sh(f"input tap {middle[0]} {middle[1]}")
        time.sleep(2)
        checks["after_tapping_middle_ending"] = field_text()
        shot(f"{name}-2d-ending-picked")
        if shortcut:
            # Backspace on the keyboard right after an autocorrect puts back what was typed
            key_w0 = CUSTOM["key_width_v18"] * d0
            backspace = (int(w0 / 2 - 2 * key_w0), int(frame[1] + bar + 2.5 * key_h))
            sh("input text teh")
            time.sleep(1)
            sh(f"input tap {space[0]} {space[1]}")
            time.sleep(2)
            checks["after_teh_space"] = field_text()
            sh(f"input tap {backspace[0]} {backspace[1]}")
            time.sleep(2)
            checks["after_backspace_undo"] = field_text()
            shot(f"{name}-2f-undo")
            # A space then the shortcut and the US spelling
            sh(f"input tap {space[0]} {space[1]}")
            time.sleep(1)
            sh("input text addr")
            time.sleep(1)
            sh(f"input tap {space[0]} {space[1]}")
            time.sleep(2)
            checks["after_addr_space"] = field_text()
            sh("input text color")
            time.sleep(1)
            sh(f"input tap {space[0]} {space[1]}")
            time.sleep(2)
            checks["after_color_space"] = field_text()
            # The word kept by the undo stays as typed
            sh("input text teh")
            time.sleep(1)
            sh(f"input tap {space[0]} {space[1]}")
            time.sleep(2)
            checks["after_kept_teh_space"] = field_text()
            shot(f"{name}-2g-shortcut")
            # Closing the keyboard saves the words learned, in the fork's own folder
            sh("input keyevent KEYCODE_BACK")
            time.sleep(3)
            checks["learned_files"] = sh(f"run-as {PKG} ls files/learned").split()
            checks["learned_journal_has_quickly"] = "quickly" in sh(f"run-as {PKG} cat files/learned/learned_words.journal")
            checks["learned_journal_keeps_teh"] = "K\tteh" in sh(f"run-as {PKG} cat files/learned/learned_words.journal")
            checks["old_file_gone"] = "learned_words.txt" not in sh(f"run-as {PKG} ls files").split()
            # Opens the keyboard again for the layout switching that follows
            sh(f"input tap {pos[0]} {pos[1]}")
            time.sleep(3)
        if numrow:
            # Taps 5 then 0 on the number row: ten keys across the five-column keyboard, or
            # across the whole screen in the dual position
            key_w0 = CUSTOM["key_width_v18"] * d0
            # (and the triple position), less the side offset on each side
            inset = side * d0
            left, cell = (inset, (w0 - 2 * inset) / 10) if position in (3, 5) else (w0 / 2 - 2.5 * key_w0, key_w0 / 2)
            y_num = int(frame[1] + BAR['height'] * d0 + numrow_h / 2)
            for k in (4, 9):
                sh(f"input tap {int(left + (k + 0.5) * cell)} {y_num}")
                time.sleep(1)
            time.sleep(1)
            checks["after_number_row"] = field_text()
            shot(f"{name}-2e-number-row")
        result["autocorrect"] = checks

    # Swipe left on the key with the emoji face (first column, top row), which switches layout,
    # three times to go round all three layouts
    d = density()
    w, h = screen_size()
    result["density"] = d
    result["screen"] = [w, h]
    if frame and custom:
        top = frame[1]
        bar = (BAR["height"] * d if suggestions else 0) + (NUMBER_ROW_HEIGHT * CUSTOM["key_height_v18"] * d if numrow else 0)
        key_w = CUSTOM["key_width_v18"] * d
        key_h = CUSTOM["key_height_v18"] * d
        x = w / 2 - 2 * key_w
        y = top + bar + 0.5 * key_h
        result["swipe_from"] = [int(x), int(y)]
        result["layouts_after_switch"] = []
        for i in range(3):
            # The two-sided layouts (187, and the fork's 229 and 230) have the key in their
            # first column; the others are four columns wide, with it in the last
            current = read_layout()
            if isinstance(current, tuple) and current[0] not in (187, 229, 230):
                x = w / 2 + 1.5 * key_w
            else:
                x = w / 2 - 2 * key_w
            # At least 120 pixels, past the keyboard's shortest swipe on a low-density screen too
            sh(f"input swipe {int(x)} {int(y)} {int(x - max(0.9 * key_w, 120))} {int(y)} 150")
            time.sleep(3)
            shot(f"{name}-3-after-switch-{i + 1}")
            result["layouts_after_switch"].append(read_layout())
            f2, _ = ime_frame()
            result.setdefault("frames_after_switch", []).append(f2)
        if numrow and isinstance(read_layout(), tuple) and read_layout()[0] == 187:
            # Taps the emoji key: the emoji screen should keep about the keyboard's height
            sh(f"input tap {int(w / 2 - 2 * key_w)} {int(y)}")
            time.sleep(3)
            f3, _ = ime_frame()
            result["frame_in_emoji"] = f3
            shot(f"{name}-5-emoji")
        if cycle and isinstance(read_layout(), tuple):
            # Swipes right on the top-left key, which moves the keyboard to the next chosen
            # position. Center (0) then Right (1), whose top-left key is at the screen's right
            result["positions_after_move"] = []
            for i in range(2):
                current = read_layout()
                x = w - 4.5 * key_w if isinstance(current, tuple) and current[5] == 1 else w / 2 - 2 * key_w
                sh(f"input swipe {int(x)} {int(y)} {int(x + max(0.9 * key_w, 120))} {int(y)} 150")
                time.sleep(3)
                shot(f"{name}-4-after-move-{i + 1}")
                after = read_layout()
                result["positions_after_move"].append(after[5] if isinstance(after, tuple) else after)
    save(f"{name}-logcat.txt", adb("logcat", "-d"))
    crashes = re.findall(r"FATAL EXCEPTION.*?(?=\n\S|\Z)", adb("logcat", "-d", "-b", "crash"), re.S)
    result["crashes"] = crashes[:3]
    result["not_responding_boxes"] = anr_windows()
    return result


def prepare_emulator():
    """Keeps the emulator's own apps out of the way of the test.

    On the CI emulator the Pixel Launcher stops answering, and its "isn't responding" box then
    sits over every app, takes the taps meant for the keyboard and is what uiautomator dumps in
    place of the test's text box. Hiding error boxes stops that; the test never needs the launcher.
    """
    for _ in range(60):
        if sh("getprop sys.boot_completed").strip() == "1" and "package:" in sh("pm path android"):
            break
        time.sleep(2)
    sh("settings put global hide_error_dialogs 1")
    # The keyboard only logs which kind of text box it's in when this is switched on
    sh("setprop log.tag.ThumbkeyPredictions DEBUG")
    sh("settings put secure anr_show_background 0")
    sh("settings put secure spell_checker_enabled 0")
    for setting in ["window_animation_scale", "transition_animation_scale", "animator_duration_scale"]:
        sh(f"settings put global {setting} 0")
    # Let the boot-time work settle before the first app opens
    time.sleep(20)
    sh("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
    save("emulator-setup.txt", "\n".join(
        f"{k}: {sh(c).strip()}" for k, c in [
            ("hide_error_dialogs", "settings get global hide_error_dialogs"),
            ("sdk", "getprop ro.build.version.sdk"),
            ("image", "getprop ro.build.fingerprint"),
            ("cpus", "nproc"),
            ("memory", "grep MemTotal /proc/meminfo"),
            ("load", "cat /proc/loadavg"),
        ]
    ))


# Typed one character at a time into another app's text box, with typos, so each key press
# fills the suggestion row and some need the typo search
PASSAGE = "i definately want to recieve teh quikc brown fox tomorow and helloiworld its a beautful day"


def cpu_ticks(pid):
    """User plus system CPU time of a process, in clock ticks (1/100 s)."""
    stat = sh(f"cat /proc/{pid}/stat")
    try:
        rest = stat[stat.rindex(")") + 2 :].split()
        return int(rest[11]) + int(rest[12])
    except (ValueError, IndexError):
        return None


def engine_timing():
    """The keyboard's own count of how long its word engine took, from its dump."""
    text = sh(f"dumpsys activity service {IME}")
    out = {}
    m = re.search(r"prediction engine: (\w+)", text)
    if m:
        out["engine"] = m.group(1)
    for key in ("bar", "space"):
        m = re.search(key + r" calls: (\d+), " + key + r" total us: (\d+)", text)
        if m:
            out[key + "_calls"] = int(m.group(1))
            out[key + "_us"] = int(m.group(2))
    return out


def benchmark(name, apk, idle=True):
    """How much CPU, memory and frame time the keyboard takes while typing, and while idle."""
    print(f"== benchmark {name}", flush=True)
    out = {"build": name, "apk_bytes": os.path.getsize(apk)}
    adb("uninstall", PKG)
    adb("install", "-r", "-t", apk, check=True)
    # A newly installed keyboard can take a moment to be listed
    for _ in range(10):
        sh(f"ime enable {IME}")
        sh(f"ime set {IME}")
        if IME in sh("settings get secure default_input_method"):
            break
        time.sleep(2)
    out["keyboard_set"] = IME in sh("settings get secure default_input_method")
    sh(f"am force-stop {FIELD_PKG}")
    sh(f"am start -W -n {FIELD_PKG}/.MainActivity --ei inputType {0x1 | 0x40 | 0x4000 | 0x20000} --ei imeOptions 0")
    time.sleep(3)
    pos = find_edit_text()
    if pos is None:
        out["error"] = "no field"
        return out
    shown = False
    for _ in range(5):
        sh(f"input tap {pos[0]} {pos[1]}")
        time.sleep(4)
        _, block = ime_frame()
        if f"package={PKG}" in block:
            shown = True
            break
        sh("input keyevent KEYCODE_BACK")
        sh(f"ime set {IME}")
        time.sleep(2)
    out["keyboard_shown"] = shown
    shot(f"benchmark-{name}-keyboard")
    pid = sh(f"pidof {PKG}").strip().split()
    if not pid:
        out["error"] = "keyboard not running"
        return out
    pid = pid[0]

    def type_passage():
        cmds = []
        for ch in PASSAGE:
            cmds.append("input keyevent 62" if ch == " " else f"input text {ch}")
        sh("; ".join(cmds))

    # Once to warm up: loads the word list and compiles the code that runs
    type_passage()
    sh("input keyevent KEYCODE_MOVE_END")
    time.sleep(3)
    sh(f"dumpsys gfxinfo {PKG} reset")
    e0 = engine_timing()
    c0 = cpu_ticks(pid)
    t0 = time.time()
    type_passage()
    t1 = time.time()
    c1 = cpu_ticks(pid)
    e1 = engine_timing()
    out["engine"] = e1.get("engine")
    # Time spent in the word engine during the measured passage, per key typed
    for key in ("bar", "space"):
        calls = e1.get(key + "_calls", 0) - e0.get(key + "_calls", 0)
        us = e1.get(key + "_us", 0) - e0.get(key + "_us", 0)
        if e1.get(key + "_calls") is not None:
            out[key + "_calls"] = calls
            out[key + "_us"] = us
            out[key + "_us_per_call"] = round(us / calls, 1) if calls else None
    if e1.get("bar_us") is not None:
        out["engine_us_per_key"] = round((out.get("bar_us", 0) + out.get("space_us", 0)) / len(PASSAGE), 1)
    time.sleep(2)
    gfx = sh(f"dumpsys gfxinfo {PKG}")
    # Shown and idle: nothing should run
    c2 = cpu_ticks(pid)
    time.sleep(30 if idle else 0)
    c3 = cpu_ticks(pid)
    mem = sh(f"dumpsys meminfo {PKG}")
    if None not in (c0, c1, c2, c3):
        out["typing_ticks"] = c1 - c0
        out["typing_ticks_per_100_keys"] = round((c1 - c0) * 100 / len(PASSAGE), 1)
        if idle:
            out["idle_ticks_30s"] = c3 - c2
    out["typing_seconds"] = round(t1 - t0, 1)
    for key, pattern in [
        ("frames", r"Total frames rendered: (\d+)"),
        ("janky_frames", r"Janky frames: (\d+)"),
        ("p90_ms", r"90th percentile: (\d+)ms"),
        ("p99_ms", r"99th percentile: (\d+)ms"),
    ]:
        m = re.search(pattern, gfx)
        if m:
            out[key] = int(m.group(1))
    m = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"\n\s*TOTAL\s+(\d+)", mem)
    if m:
        out["pss_kb"] = int(m.group(1))
    save(f"benchmark-{name}-gfxinfo.txt", gfx)
    save(f"benchmark-{name}-meminfo.txt", mem)
    sh("input keyevent KEYCODE_BACK")
    return out


def push_private(local_text, remote):
    """Writes a file into the app's private folder."""
    local = os.path.join(OUT, "_push.tmp")
    with open(local, "w") as f:
        f.write(local_text)
    adb("push", local, "/data/local/tmp/_push.tmp", check=True)
    sh("chmod 644 /data/local/tmp/_push.tmp")
    sh(f"run-as {PKG} mkdir -p {os.path.dirname(remote)}")
    sh(f"run-as {PKG} cp /data/local/tmp/_push.tmp {remote}")


def backup_round_trip(name, apk):
    """
    A settings backup made and restored the way the Backup and restore screen does it (through
    the debug build's test receiver, without the file picker): the backup holds the settings
    database, the learned words and shortcuts and the fork's own settings, and restoring it brings
    all three back after they were changed.
    """
    print(f"== {name}", flush=True)
    result = {"scenario": name}
    adb("uninstall", PKG)
    adb("install", "-r", "-t", apk, check=True)
    apply_custom_settings()
    push_private("# Thumbkey learned words v1\ns\taddr\t1 Main St\nw\tzebrafish\t7\n", "files/learned/learned_words.txt")
    push_private(
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
        '    <boolean name="number_row" value="true" />\n    <int name="side_offset" value="37" />\n</map>\n',
        "shared_prefs/fork_settings.xml",
    )
    receiver = f"{PKG}/com.dessalines.thumbkey.BackupTestReceiver"
    adb("logcat", "-c")
    sh(f"am broadcast -n {receiver} --es action export")
    time.sleep(10)
    result["export_result"] = sh(f"run-as {PKG} cat files/test-backup-result.txt").strip()
    data = adb("exec-out", "run-as", PKG, "cat", "files/test-backup.zip", binary=True)
    try:
        z = zipfile.ZipFile(io.BytesIO(data))
        result["zip_entries"] = sorted(z.namelist())
        result["zip_has_addr"] = "addr" in z.read("thumbkey-fork/learned_words.txt").decode(errors="replace")
        result["zip_has_side_offset"] = "side_offset\t37" in z.read("thumbkey-fork/settings.txt").decode(errors="replace")
    except Exception as e:
        result["zip_error"] = str(e)
    # Everything changed after the backup: other settings, no learned words, the fork's settings off
    sh(f"am force-stop {PKG}")
    apply_custom_settings({"key_width_v18": 60, "keyboard_layouts": "21"})
    sh(f"am force-stop {PKG}")
    sh(f"run-as {PKG} rm -rf files/learned")
    push_private(
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
        '    <boolean name="number_row" value="false" />\n    <int name="side_offset" value="0" />\n</map>\n',
        "shared_prefs/fork_settings.xml",
    )
    result["changed_layout"] = read_layout()
    sh(f"am broadcast -n {receiver} --es action import")
    time.sleep(15)
    result["import_result"] = sh(f"run-as {PKG} cat files/test-backup-result.txt").strip()
    learned = sh(f"run-as {PKG} cat files/learned/learned_words.txt") + sh(f"run-as {PKG} cat files/learned/learned_words.journal")
    result["restored_addr"] = "addr" in learned
    result["restored_zebrafish"] = "zebrafish" in learned
    prefs = sh(f"run-as {PKG} cat shared_prefs/fork_settings.xml")
    result["restored_side_offset"] = 'name="side_offset" value="37"' in prefs
    result["restored_number_row"] = 'name="number_row" value="true"' in prefs
    sh(f"am force-stop {PKG}")
    result["restored_layout"] = read_layout()
    save(f"{name}-logcat.txt", adb("logcat", "-d"))
    crashes = re.findall(r"FATAL EXCEPTION.*?(?=\n\S|\Z)", adb("logcat", "-d", "-b", "crash"), re.S)
    result["crashes"] = crashes[:3]
    result["not_responding_boxes"] = anr_windows()
    return result


def tablet(scenarios):
    """
    Scenarios on a screen the size of a Galaxy Tab S10+ held sideways (2800x1752 at 340 dpi, so
    1317 by 824 dp), then the phone again. Drawn at half the pixels and half the density, the
    same size in dp, so the emulator's software graphics keep up.
    """
    sh("wm size 1400x876")
    sh("wm density 170")
    time.sleep(5)
    out = []
    try:
        for run_args, run_kwargs in scenarios:
            try:
                out.append(run(*run_args, **run_kwargs))
            except Exception as e:
                out.append({"scenario": run_args[0], "error": str(e)})
    finally:
        sh("wm size reset")
        sh("wm density reset")
        time.sleep(5)
    return out


def anr_windows():
    """Names of any "isn't responding" boxes showing now."""
    return re.findall(r"Application Not Responding: (\S+)\}", sh("dumpsys window windows"))


# Every scenario's result so far, saved even if the test stops partway, so what ran can be seen
RESULTS = []


def main():
    prepare_emulator()
    fork = sys.argv[2]
    upstream = sys.argv[3]
    global AUTOFILL_APK
    fieldtest = sys.argv[4] if len(sys.argv) > 4 else None
    AUTOFILL_APK = sys.argv[5] if len(sys.argv) > 5 else None
    personal = sys.argv[6] if len(sys.argv) > 6 else None
    # The last released build, to compare speed against
    previous = sys.argv[7] if len(sys.argv) > 7 and os.path.exists(sys.argv[7]) else None
    # The same phone build with the Kotlin word engine, to compare the Rust one against
    kotlin = sys.argv[8] if len(sys.argv) > 8 and os.path.exists(sys.argv[8]) else None
    results = RESULTS
    if fieldtest:
        adb("install", "-r", "-t", fieldtest, check=True)
        results.append(run("F-fork-other-apps-text-boxes", fork, True, True, fields=True))
        if personal:
            results.append(
                run("G-phone-build-over-debug-build", fork, True, True, fields=True, upgrade_to=personal)
            )
    results += [
        run("A-upstream-custom-settings", upstream, True, None),
        run("B-fork-custom-settings-suggestions-off", fork, True, False),
        # Also: backspace undoes an autocorrect, a text shortcut, Australian spelling, and the
        # learned words saved in their own folder
        run("C-fork-custom-settings-suggestions-on", fork, True, True, shortcut=True),
        # The suggestion row's own sliders: taller, and only as wide as the keyboard
        run("H-fork-taller-keyboard-width-row", fork, True, True, bar={"height": 56, "width": 0, "count": 7, "font": 22}),
        # The fork's dual versions of the symbols and compose layouts, with words symbols dual
        run("I-fork-dual-layouts", fork, True, True, layouts=[229, 187, 230], cycle=["Center", "Right"]),
        # The number row above the keys, with autocorrect and layout switching under it
        run("J-fork-number-row", fork, True, True, numrow=True),
        # The dual position, where the suggestion row reaches across the whole screen and the
        # number row splits, 1 to 5 on the left and 6 to 0 on the right
        run("K-fork-dual-position-row", fork, True, True, numrow=True, position=3),
        run("D-upstream-default-settings", upstream, False, None),
        # Default settings, with the number row on as it is by default
        run("E-fork-default-settings", fork, False, True, numrow=None),
        # On a tablet-sized screen: the dual position, with its suggestion row and number row
        # across the screen
        # (the triple position after it: keyboards at both sides and in the middle, moved in
        # from the screen's edges by the side offset, typed on the middle keyboard)
        *tablet(
            [
                (("L-tablet-dual", fork, True, True), {"numrow": True, "position": 3}),
                (("M-tablet-triple-side-offset", fork, True, True), {"numrow": True, "position": 5, "side": 60}),
            ]
        ),
    ]
    try:
        results.append(backup_round_trip("N-backup-round-trip", fork))
    except Exception as e:
        results.append({"scenario": "N-backup-round-trip", "error": str(e)})
    # Speed: the same typing with each build, the upstream one first
    bench = []
    if fieldtest:
        bench.append(benchmark("upstream-debug", upstream))
        bench.append(benchmark("fork-debug", fork))
        if previous:
            bench.append(benchmark("previous-release", previous))
        if personal:
            bench.append(benchmark("fork-phone-build", personal))
        # Rust against Kotlin, taking turns so neither gets a quieter emulator
        if personal and kotlin:
            bench.append(benchmark("kotlin-phone-build", kotlin))
            for i in (2, 3):
                bench.append(benchmark(f"rust-run-{i}", personal, idle=False))
                bench.append(benchmark(f"kotlin-run-{i}", kotlin, idle=False))
    save("benchmark.json", json.dumps(bench, indent=2))
    results.append({"scenario": "Z-benchmark", "benchmark": bench, "crashes": [], "not_responding_boxes": anr_windows()})
    # Any app that stopped answering during the test, with what its main thread was doing
    save("anr-reports.txt", sh("dumpsys dropbox --print data_app_anr") + sh("dumpsys dropbox --print system_app_anr"))
    save("results.json", json.dumps(results, indent=2, default=str))
    print(json.dumps(results, indent=2, default=str))


try:
    main()
except BaseException:
    save("results.json", json.dumps(RESULTS + [{"scenario": "test-stopped", "error": "the test stopped partway"}], indent=2, default=str))
    raise

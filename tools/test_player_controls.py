"""Static integration guards; real video surface rendering still needs Android device testing."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "src/com/dsh/m3u8tool"
p = (JAVA / "PlayerActivity.java").read_text()
m = (JAVA / "MainActivity.java").read_text()
t = (JAVA / "UiTheme.java").read_text()
assert p.index("leftBar.addView(playBtn") < p.index("leftBar.addView(shotBtn")
assert p.index("leftBar.addView(speedBtn") < p.index("leftBar.addView(resetZoomBtn")
assert "controls.addView(playBtn" not in p
assert "hud.setBackgroundColor(Color.TRANSPARENT)" in p
assert "hud = mkText(\"\", 11, Color.WHITE, false)" in p
assert "topBar.setBackgroundColor(landscape ? Color.TRANSPARENT" in p
assert "bottomBar.setBackgroundColor(landscape ? Color.TRANSPARENT" in p
assert "root.setMotionEventSplittingEnabled(false)" in p
assert "case MotionEvent.ACTION_POINTER_DOWN:" in p and "case MotionEvent.ACTION_POINTER_UP:" in p
assert "if (pinch.active) {" in p
assert "video.setScaleX(videoTransform.scale)" in p and "video.setTranslationX(videoTransform.x)" in p
assert "if (locked || !prepared) return;" in p
assert "backBtn.setEnabled(!locked)" in p and "forwardBtn.setEnabled(!locked)" in p
assert "SKIP_BUTTON_MS = 10000" in p
assert "playBtn.setImageResource(icon)" in p and "bottomPlayBtn.setImageResource(icon)" in p
assert "videoTransform.reset();" in p
assert "parseBtn.setBackground(UiTheme.glassButton(this))" in m and "parseBtn.setTextColor(UiTheme.GOLD)" in m
assert "setHomeActionIcon(playBtn, R.drawable.ic_play" in m
assert "setHomeActionIcon(downloadBtn, R.drawable.ic_download" in m
assert "0x337C9BCD" in t and "0x146F8EC0" in t
for name in ["ic_play", "ic_pause", "ic_download", "ic_replay_10", "ic_forward_10"]:
    root = ET.parse(ROOT / f"res/drawable/{name}.xml").getroot()
    assert root.tag == "vector" and root.findall("path")
print("Player/home integration guards verified")

"""Guard the resource/native palette and readable text; no emulator or signing key needed."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
src=(ROOT/"src/com/dsh/m3u8tool/UiTheme.java").read_text()
palette={key:int(value,16) for key,value in re.findall(r"static final int ([A-Z_]+)\s*=\s*0x([0-9A-Fa-f]{8});",src)}
colors={x.attrib["name"]:int(x.text.lstrip("#"),16) for x in ET.parse(ROOT/"res/values/theme_colors.xml").getroot()}
for resource,key in {"theme_bg":"BG","theme_card":"CARD","theme_text":"TEXT","theme_sub":"SUB","theme_cyan":"CYAN","theme_ripple":"RIPPLE"}.items():
    expected=palette[key] if key=="RIPPLE" else palette[key]&0xFFFFFF
    assert colors[resource]==expected,(resource,key)
for resource,key,opacity in (("theme_glass_top","CARD_TOP",225),("theme_glass_bottom","CARD_BOTTOM",210),("theme_glass_border","BORDER",180)):
    assert colors[resource]==((palette[key]&0xFFFFFF)|(opacity<<24)),resource

def luminance(c):
    channels=[((c>>s)&255)/255 for s in (16,8,0)]
    channels=[x/12.92 if x<=.04045 else ((x+.055)/1.055)**2.4 for x in channels]
    return sum(a*b for a,b in zip(channels,(.2126,.7152,.0722)))

def contrast(a,b):
    low,high=sorted((luminance(a),luminance(b)))
    return (high+.05)/(low+.05)

for color in ("TEXT","SUB","DIM","CYAN"):
    for background in ("BG","CARD_TOP","CARD","INPUT","BUTTON"):
        assert contrast(palette[color],palette[background])>=4.5,(color,background)
for color in ("ACCENT_START","ACCENT","ACCENT_END"):
    assert contrast(0xFFFFFF,palette[color])>=4.5,color
main=(ROOT/"src/com/dsh/m3u8tool/MainActivity.java").read_text()
for card in ("sourceCard","card","settings"):
    assert f"{card}.setPadding(dp(14), dp(10), dp(14), dp(10));" in main,card
assert "heightPixels * 0.5f" in main,"download dialog must retain half-screen height"
dialog=(ROOT/"src/com/dsh/m3u8tool/DialogSkin.java").read_text()
assert "UiTheme.card(c,16,true,active)" in dialog and "panel.setBackgroundColor(Color.TRANSPARENT)" in dialog
print("Theme palette, contrast, home card padding and half-screen dialog verified.")

"""Guard the restored opaque theme, compact chooser and unchanged home geometry."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
src=(ROOT/"src/com/dsh/m3u8tool/UiTheme.java").read_text()
palette={key:int(value,16) for key,value in re.findall(r"static final int ([A-Z_]+)\s*=\s*0x([0-9A-Fa-f]{8});",src)}
assert palette["BG"]==0xFF090E23 and palette["CARD"]==0xFF131D37
styles=ET.parse(ROOT/"res/values/styles.xml").getroot()
for name in ("android:windowBackground","android:statusBarColor","android:navigationBarColor"):
    assert styles.find(f"./style[@name='AppTheme']/item[@name='{name}']").text=="#090E23"
gradient=ET.parse(ROOT/"res/drawable/dialog_bg.xml").getroot().find("gradient")
ns="{http://schemas.android.com/apk/res/android}"
assert gradient.attrib[ns+"startColor"]=="#192742"
assert gradient.attrib[ns+"endColor"]=="#181B3A"
main=(ROOT/"src/com/dsh/m3u8tool/MainActivity.java").read_text()
for card in ("sourceCard","card","settings"):
    assert f"{card}.setPadding(dp(14), dp(10), dp(14), dp(10));" in main,card
assert "heightPixels * 0.5f" in main
assert "panel.setBackground(round(C_CARD, 20, C_BORDER))" in main
assert main.count("DialogSkin.choices(")==4
dialog=(ROOT/"src/com/dsh/m3u8tool/DialogSkin.java").read_text()
for pattern in ("panel.setBackground(UiTheme.surface(a,UiTheme.CARD,20,UiTheme.BORDER))",
                "row.setMinimumHeight(dp(a,44))","row.setPadding(dp(a,10),dp(a,5),dp(a,10),dp(a,5))",
                "heightPixels*.50f","View.MeasureSpec.AT_MOST","d.setCanceledOnTouchOutside(true)",
                "d.dismiss();selected.onClick(d,choice);"):
    assert pattern in dialog,pattern
assert "panel.setBackgroundColor(Color.TRANSPARENT)" not in dialog
assert "->" not in dialog and "::" not in dialog
print("Original opaque theme, home geometry, half-screen downloads and compact local selector verified.")

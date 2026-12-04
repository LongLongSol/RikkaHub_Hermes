"""Extract the production preview documents and generate one mixed chat message."""
import html
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

revision, output = sys.argv[1:]
output = Path(output)
output.mkdir(parents=True, exist_ok=True)
richtext = "app/src/main/java/me/rerere/rikkahub/ui/components/richtext/"


def source(name):
    path = richtext + name + ".kt"
    if revision == "working":
        return Path(path).read_text()
    return subprocess.check_output(["git", "show", f"{revision}:{path}"], text=True)


code = source("HighlightCodeBlock")


def template(source_text, name):
    return re.search(rf'{name}.*?"""(.*?)"""', source_text, re.S)[1]


touch = template(code, "private const val INLINE_TOUCH_NEGOTIATION_JS")
svg_shell = template(code, "fun buildStreamingSvgShellHtml").replace(
    "$INLINE_TOUCH_NEGOTIATION_JS", touch
)
classes = []
for name in ("SVG_GRAPHICS", "SVG_PROGRESSIVE_CONTAINERS"):
    classes.extend(re.findall(r'"(\w+)"', re.search(rf"{name} = setOf\((.*?)\)", code, re.S)[1]))
svg_shell = re.sub(r"\$\{\(SVG_GRAPHICS[^\n]+\}", ", ".join(map(repr, classes)), svg_shell)
(output / "svg.html").write_text(svg_shell)


def svg(rows):
    items = []
    for i in range(rows):
        for col in range(20):
            x, y = 15 * col + 7, 15 * i + 7
            hue = (17 * col + 8 * i) % 360
            items.append(f'<circle cx="{x}" cy="{y}" r="6.5" fill="hsl({hue},70%,44%)"/>')
        items.append(f'<text x="4" y="{15 * i + 10}" font-size="8" fill="white">{i:02}</text>')
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 {15 * rows}">' + "".join(items) + "</svg>"


for rows in (12, 64, 200):
    (output / f"svg-{rows}.js").write_text(f"window.__updateSvg({json.dumps(svg(rows))});")

bridge = template(code, "private const val INLINE_HTML_BRIDGE_SCRIPT").replace(
    "$INLINE_TOUCH_NEGOTIATION_JS", touch
)
dom = """<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
<style>
html,body { margin:0; background:transparent }
section { height:940px; background:repeating-linear-gradient(#fff3db 0 24px,#f1f7fe 24px 48px) }
button { margin:8px;width:145px;height:48px }
canvas { display:block;touch-action:none }
</style>
<section><button>Count 0</button><canvas width="280" height="120"></canvas><div id="items"></div></section>
<script>
let clicks=0, moves=0;
const button=document.querySelector("button"), canvas=document.querySelector("canvas"),
      ctx=canvas.getContext("2d");
function paint(x) {
  ctx.fillStyle="#e3ebff";ctx.fillRect(0,0,280,120);
  ctx.fillStyle="#285caf";ctx.beginPath();ctx.arc(x,60,22,0,2*Math.PI);ctx.fill();
}
paint(45);
button.onclick=()=>{button.textContent="Count "+(++clicks);paint(85)};
canvas.onpointerdown=e=>canvas.setPointerCapture(e.pointerId);
canvas.onpointermove=e=>{if(e.buttons){moves++;paint(e.offsetX)}};
document.querySelector("#items").innerHTML=Array.from({length:800},(_,i)=>
  '<span style="display:inline-block;color:hsl('+(i%360)+',80%,36%)">◆</span>').join("");
window.reportState=()=>[clicks,moves,innerHeight,document.querySelector("section").offsetHeight];
</script>"""
(output / "interactive.html").write_text(dom + bridge)
stream = template(code, "fun buildStreamingHtmlShellHtml").replace("$INLINE_TOUCH_NEGOTIATION_JS", touch)
for name, document in (("html-shell.html", stream),):
    (output / name).write_text(document)

mermaid = template(source("Mermaid"), "private fun buildMermaidHtml")
diagram = "flowchart TD\n" + "\n".join(
    f'N{i}["Stage {i:02}"] --> N{i+1}["Stage {i+1:02}"]' for i in range(52)
)
mermaid = mermaid.replace("${code.escapeHtml()}", html.escape(diagram)).replace(
    "${WEB_VIEW_ASSET_URL}", "file:///android_asset"
)
colors = ("#e4e6f8", "#303451", "#eae0f0", "#4a3a55", "#dbe8ee", "#263e43")
for i, name in enumerate(dict.fromkeys(re.findall(r"\$\{(\w+)\}", mermaid))):
    mermaid = mermaid.replace("${" + name + "}", colors[i % len(colors)])
(output / "mermaid.html").write_text(mermaid)
(output / "html").mkdir(exist_ok=True)
path = "app/src/main/assets/html/mermaid.min.js"
if revision == "working":
    shutil.copyfile(path, output / "html/mermaid.min.js")
else:
    (output / "html/mermaid.min.js").write_bytes(subprocess.check_output(["git", "show", f"{revision}:{path}"]))

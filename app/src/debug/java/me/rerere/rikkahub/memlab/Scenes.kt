package me.rerere.rikkahub.memlab

/**
 * Deterministic heavy preview documents for the measurement scene.
 *
 * These are the three shapes the chat page struggles with when one message carries several
 * previews: a long SVG with thousands of shapes, an interactive HTML page with a canvas and a
 * large DOM, and a Mermaid graph with dozens of edges.
 */
internal object Scenes {
    /** Same SVG artwork with a quarter of the shapes: tells content cost from viewport cost. */
    fun svgLight(): String = svgShapes(rows = 30, cols = 34)

    /** Same shape count squashed into a short document: tells whether cost follows the viewport. */
    fun svgShort(): String = svgShapes(rows = 60, cols = 67, height = 700)

    fun svg(): String = svgShapes(rows = 60, cols = 67, height = 2600)

    private fun svgShapes(rows: Int, cols: Int, height: Int = 2600): String = buildString {
        append("<svg xmlns='http://www.w3.org/2000/svg' width='900' height='$height' viewBox='0 0 900 $height'>")
        append("<defs>")
        for (i in 0 until 8) {
            append("<linearGradient id='g$i' x1='0' y1='0' x2='1' y2='1'>")
            append("<stop offset='0' stop-color='hsl(${i * 45},70%,60%)'/>")
            append("<stop offset='1' stop-color='hsl(${i * 45 + 30},70%,35%)'/>")
            append("</linearGradient>")
        }
        append("</defs>")
        append("<rect width='900' height='$height' fill='#101418'/>")
        var row = 0
        while (row < rows) {
            var col = 0
            while (col < cols) {
                val index = row * cols + col
                val x = 6 + col * 13
                val y = 6 + row * 43
                when (index % 3) {
                    0 -> append("<circle cx='${x + 5}' cy='${y + 18}' r='5' fill='url(#g${index % 8})'/>")
                    1 -> append("<rect x='$x' y='$y' width='11' height='36' rx='2' fill='url(#g${index % 8})'/>")
                    else -> append(
                        "<path d='M$x ${y + 36} L${x + 5} $y L${x + 10} ${y + 36} Z' fill='url(#g${index % 8})'/>"
                    )
                }
                col++
            }
            row++
        }
        append("</svg>")
    }

    /** Compact HTML page: renders under the platform cache limit on the current build too. */
    fun htmlShort(): String = html(cells = 60)

    fun html(cells: Int = 800): String = """
        <!doctype html>
        <html>
        <head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
          body { margin: 0; background: #12161c; color: #e6edf3; font: 12px system-ui, sans-serif; }
          #stage { width: 100%; height: 220px; display: block; }
          #grid { display: grid; grid-template-columns: repeat(8, 1fr); gap: 4px; padding: 8px; }
          .cell { background: #1f2630; border-radius: 4px; padding: 6px 2px; text-align: center; }
          #bar { display: flex; gap: 8px; align-items: center; padding: 8px; }
          button { background: #2f81f7; color: #fff; border: 0; border-radius: 6px; padding: 8px 14px; font: inherit; }
          #out { color: #7ee787; }
        </style>
        </head>
        <body>
        <canvas id="stage" width="720" height="440"></canvas>
        <div id="bar"><button id="tap">tap 0</button><span id="out">ready</span></div>
        <div id="grid"></div>
        <script>
          var grid = document.getElementById('grid');
          for (var i = 0; i < $cells; i++) {
            var cell = document.createElement('div');
            cell.className = 'cell';
            cell.textContent = i;
            grid.appendChild(cell);
          }
          var stage = document.getElementById('stage');
          var ctx = stage.getContext('2d');
          var t = 0;
          function frame() {
            t += 1;
            ctx.fillStyle = '#0b0f14';
            ctx.fillRect(0, 0, stage.width, stage.height);
            for (var k = 0; k < 220; k++) {
              var angle = t * 0.01 + k * 0.11;
              var radius = 40 + (k % 9) * 18;
              ctx.fillStyle = 'hsl(' + ((k * 13 + t) % 360) + ',80%,60%)';
              ctx.fillRect(360 + Math.cos(angle) * radius, 220 + Math.sin(angle) * radius, 6, 6);
            }
            requestAnimationFrame(frame);
          }
          frame();
          var taps = 0;
          document.getElementById('tap').addEventListener('click', function () {
            taps += 1;
            document.getElementById('tap').textContent = 'tap ' + taps;
            document.getElementById('out').textContent = 'clicked ' + taps;
          });
          document.body.dataset.ready = '1';
        </script>
        </body>
        </html>
    """.trimIndent()

    fun mermaid(): String = buildString {
        append("flowchart TD\n")
        append("  N0[Start]\n")
        var index = 1
        while (index <= 52) {
            val previous = index - 1
            val edgeIndex = 52 - index
            if (edgeIndex % 4 == 0) {
                append("  N$previous --> N$index\n")
            } else if (edgeIndex % 4 == 1) {
                append("  N$previous -.-> N$index\n")
            } else if (edgeIndex % 4 == 2) {
                append("  N$previous ==> N$index\n")
            } else {
                append("  N$previous -->|e$index| N$index\n")
            }
            if (index % 7 == 0 && previous > 2) {
                append("  N$previous --> N${index - 3}\n")
            }
            index++
        }
    }
}

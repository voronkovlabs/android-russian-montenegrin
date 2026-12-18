"""Панно кандидатов: картинка, под ней черногорское слово, русское толкование и
subject, по которому её рисовали. Пишет `cand/panno.html` рядом с картинками
(пути относительные, открывать прямо из папки).

    python_embeded/python.exe research/tools/picture_panno.py
"""
import html
import json
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import picture_pipeline as P  # noqa: E402
import siglip_score as S  # noqa: E402


def main():
    st = P.load_state()
    pr = P.prompts()
    gl = S.glosses()
    cards = []
    for lemma, w in st["words"].items():
        for seed in w.get("seeds", []):
            path = P.webp_path(lemma, seed)
            if not os.path.exists(path):
                continue
            rel = os.path.relpath(path, P.WORK).replace(os.sep, "/")
            subj = pr.get(lemma, {}).get("subject", "")
            e = html.escape
            cards.append(
                f'<figure data-k="{e((lemma + " " + gl.get(lemma, "") + " " + subj).lower())}">'
                f'<img loading="lazy" src="{e(rel)}" alt="{e(lemma)}">'
                f'<figcaption><b>{e(lemma)}</b><i>{e(gl.get(lemma, ""))}</i>'
                f'<span>{e(subj)}</span></figcaption></figure>')
    page = f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Панно кандидатов</title><style>
:root{{--bg:#0B1220;--card:#162033;--fg:#E8EEF6;--muted:#93A3B8;--acc:#F2B544}}
body{{margin:0;background:var(--bg);color:var(--fg);font:14px system-ui,sans-serif}}
header{{position:sticky;top:0;background:var(--bg);padding:12px 16px;display:flex;gap:16px;align-items:center;z-index:1}}
input{{flex:1;max-width:420px;padding:8px 10px;border-radius:8px;border:1px solid #2A3A55;background:var(--card);color:var(--fg)}}
main{{display:grid;grid-template-columns:repeat(auto-fill,minmax(200px,1fr));gap:12px;padding:0 16px 24px}}
figure{{margin:0;background:var(--card);border-radius:12px;padding:10px}}
img{{width:100%;aspect-ratio:1;display:block}}
figcaption{{display:flex;flex-direction:column;gap:3px;margin-top:6px}}
b{{color:var(--acc);font-size:16px}} i{{font-style:normal}} span{{color:var(--muted);font-size:12px}}
</style></head><body><header><input id="q" placeholder="поиск: слово, толкование, subject">
<span id="n">{len(cards)} картинок</span></header><main>{''.join(cards)}</main>
<script>
const f=[...document.querySelectorAll('figure')],n=document.getElementById('n');
document.getElementById('q').oninput=e=>{{const q=e.target.value.toLowerCase();let c=0;
f.forEach(x=>{{const s=x.dataset.k.includes(q);x.style.display=s?'':'none';c+=s}});n.textContent=c+' картинок'}};
</script></body></html>"""
    out = os.path.join(P.WORK, "panno.html")
    with open(out, "w", encoding="utf-8") as fh:
        fh.write(page)
    print(out, len(cards))


if __name__ == "__main__":
    main()

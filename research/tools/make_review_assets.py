"""Круг проверки в самом APK: по одной картинке-кандидату на слово в
`assets/review/<лемма>.webp` плюс `round.txt`. Берётся лучшая из уже
нарисованных по p(своё) у SigLIP; у слов без оценки — первая.

Какой seed ушёл в круг, пишется в `research/data/kartinki-krug5.tsv`: по нему
принятое потом переносится в `assets/pictures/`, а отвергнутое — в переписку
промптов.

    python_embeded/python.exe research/tools/make_review_assets.py
"""
import os
import shutil
import sys

sys.path.insert(0, os.path.dirname(__file__))
import picture_pipeline as P  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "src", "app", "src", "main", "assets", "review")
TSV = os.path.join(ROOT, "research", "data", "kartinki-krug5.tsv")


def main():
    st = P.load_state()
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    rows, lemmas = [], []
    for lemma, w in st["words"].items():
        have = [s for s in w.get("seeds", []) if os.path.exists(P.webp_path(lemma, s))]
        if not have:
            continue
        sc = w.get("scores", {})
        best = max(have, key=lambda s: sc.get(str(s), {}).get("p", -1.0))
        shutil.copyfile(P.webp_path(lemma, best), os.path.join(OUT, lemma + ".webp"))
        info = sc.get(str(best), {})
        rows.append(f"{lemma}\t{best}\t{info.get('p', '')}\t{info.get('rank', '')}")
        lemmas.append(lemma)
    with open(os.path.join(OUT, "round.txt"), "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(lemmas) + "\n")
    with open(TSV, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("lemma\tseed\tp\trank\n" + "\n".join(rows) + "\n")
    print(len(lemmas), "картинок в", OUT)


if __name__ == "__main__":
    main()

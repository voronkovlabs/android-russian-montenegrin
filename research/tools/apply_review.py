"""Принятое в круге проверки — в словарь картинок.

Берёт выгрузку оценок с телефона (`picture-review-<круг>.json`) и список того,
что ушло в круг (`research/data/kartinki-krug<круг>.tsv`):

* принятое копируется из `assets/review/` в `assets/pictures/` (своя картинка
  заменяет старую), а его промпт дописывается в `kartinki-prompty.json`;
* отвергнутое пишется в `research/data/kartinki-otvergnuto-<круг>.tsv` вместе
  с комментарием — это вход для переписки промптов.

    python research/tools/apply_review.py <picture-review-5.json> [круг]

Круг 6 — переделка отвергнутого в пятом (папка `cand-redo`, промпты
`kartinki-prompty-redo.json`). Часть его картинок уже стоит в `pictures/` по
выбору Claude (`"checked": "claude"`); отвергнутая владельцем такая картинка
из словаря убирается — непроверенной человеком она остаться не должна.
"""
import json
import os
import shutil
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ASSETS = os.path.join(ROOT, "src", "app", "src", "main", "assets")
DATA = os.path.join(ROOT, "research", "data")
OUT = r"C:\Users\svoro\projects\ComfyUI_windows_portable\ComfyUI\output\crnogorski"
# круг → (папка кандидатов, файл промптов с subject); по умолчанию — круг 5
SRC = {"6": ("cand-redo", "kartinki-prompty-redo.json"),
       "7": ("cand-redo2", "kartinki-prompty-redo2.json")}


def main():
    review = json.load(open(sys.argv[1], encoding="utf-8"))
    rnd = sys.argv[2] if len(sys.argv) > 2 else str(review.get("round", 5))
    seeds = {}
    for line in open(os.path.join(DATA, f"kartinki-krug{rnd}.tsv"), encoding="utf-8").read().splitlines()[1:]:
        lemma, seed, *_ = line.split("\t")
        seeds[lemma] = seed
    work, subj = SRC.get(rnd, ("cand", "kartinki-prompty-novye.json"))
    novye = json.load(open(os.path.join(DATA, subj), encoding="utf-8"))
    state = json.load(open(os.path.join(OUT, work, "state.json"), encoding="utf-8"))["words"]
    pp = os.path.join(DATA, "kartinki-prompty.json")
    prompty = json.load(open(pp, encoding="utf-8"))

    acc, rej = 0, []
    for it in review["items"]:
        lemma, verdict = it["lemma"], it["verdict"]
        if verdict == "accept":
            shutil.copyfile(os.path.join(ASSETS, "review", lemma + ".webp"),
                            os.path.join(ASSETS, "pictures", lemma + ".webp"))
            prompty[lemma] = {
                "prompt": state.get(lemma, {}).get("prompt", ""),
                "subject": novye.get(lemma, {}).get("subject", ""),
                "file": f"{work}/{lemma}/{seeds.get(lemma, '')}.webp",
                "round": int(rnd),
            }
            if it["comment"].strip():
                prompty[lemma]["comment"] = it["comment"].strip()
            acc += 1
        elif verdict == "reject":
            if prompty.get(lemma, {}).get("checked") == "claude":
                os.remove(os.path.join(ASSETS, "pictures", lemma + ".webp"))
                del prompty[lemma]
            rej.append((lemma, novye.get(lemma, {}).get("subject", ""), it["comment"].strip().replace("\n", " ")))

    with open(pp, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(dict(sorted(prompty.items())), fh, ensure_ascii=False, indent=1)
        fh.write("\n")
    with open(os.path.join(DATA, f"kartinki-otvergnuto-{rnd}.tsv"), "w", encoding="utf-8", newline="\n") as fh:
        fh.write("lemma\tsubject\tcomment\n")
        for r in rej:
            fh.write("\t".join(r) + "\n")
    print(f"принято {acc}, отвергнуто {len(rej)}")


if __name__ == "__main__":
    main()

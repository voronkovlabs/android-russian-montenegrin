"""Оценка списка картинок классификатором SigLIP 2 — с остановкой и продолжением.

Вход — TSV `лемма<TAB>путь к картинке[<TAB>метка]`, классы — весь словарь
(`research/data/kartinki-en.tsv`, одинаковое название = один класс). Каждая
картинка получает логиты по всем классам на двух фонах тем приложения.

    python_embeded/python.exe research/tools/classify_pictures.py СПИСОК.tsv КАТАЛОГ
    python_embeded/python.exe research/tools/classify_pictures.py stop КАТАЛОГ
    python_embeded/python.exe research/tools/classify_pictures.py status КАТАЛОГ

Работа идёт батчами по 32 картинки; каждый батч — свой файл в `КАТАЛОГ/parts/`,
готовые пропускаются. `stop` кладёт флаг `PAUSE`: текущий батч дописывается,
модель выгружается, процесс выходит. Повторный запуск снимает флаг и
продолжает. Прогресс — `КАТАЛОГ/progress.json`.

Когда все батчи готовы, собирается выход: `logits-dark.npy`, `logits-light.npy`,
`images.json`, `labels.json` и `svodka.tsv` (вероятность своего класса, его
место, сигмоида пары, пятёрка лидеров).
"""
import json
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import siglip_score as S  # noqa: E402

TOP = 5


def read_list(path):
    rows = []
    for line in open(path, encoding="utf-8"):
        if line.strip():
            parts = line.rstrip("\n").split("\t")
            rows.append((parts[0], parts[1], parts[2] if len(parts) > 2 else ""))
    return rows


def part(out, theme, i):
    return os.path.join(out, "parts", f"{theme}-{i:05d}.npy")


def run(list_path, out):
    os.makedirs(os.path.join(out, "parts"), exist_ok=True)
    pause = os.path.join(out, "PAUSE")
    if os.path.exists(pause):
        os.remove(pause)
    rows = read_list(list_path)
    labels, classes, own = S.load_classes()
    missing = [l for l, _, _ in rows if l not in own]
    if missing:
        sys.exit(f"нет английского названия: {missing[:20]}")
    batches = range(0, len(rows), S.BATCH)
    todo = [(t, i) for t in S.BACKGROUNDS for i in batches if not os.path.exists(part(out, t, i))]
    total = len(batches) * len(S.BACKGROUNDS)
    prog = S.Progress(out, "siglip", total * S.BATCH, (total - len(todo)) * S.BATCH)
    if todo:
        scorer = S.Scorer(labels, out)
        try:
            for n, (theme, i) in enumerate(todo):
                if S.paused(out):
                    prog.update(f"{theme}:{i}", paused=True)
                    print("пауза: модель выгружена, продолжить — тот же запуск")
                    return False
                m = scorer.logits([p for _, p, _ in rows[i:i + S.BATCH]], S.BACKGROUNDS[theme])
                tmp = part(out, theme, i) + ".tmp.npy"
                np.save(tmp, m.astype(np.float32))
                os.replace(tmp, part(out, theme, i))
                prog.update(f"{theme}:{rows[i][0]}", done=(total - len(todo) + n + 1) * S.BATCH)
                print(f"\r{theme} {i + len(m)}/{len(rows)}", end="", flush=True)
            print(f"\nвидеопамять, пик: {scorer.torch.cuda.max_memory_allocated() / 2**30:.1f} ГБ")
        finally:
            scorer.close()
    assemble(rows, out, labels, classes, own)
    prog.phase = "готово"
    prog.update(None, done=prog.total)
    return True


def assemble(rows, out, labels, classes, own):
    logits = {t: np.concatenate([np.load(part(out, t, i)) for i in range(0, len(rows), S.BATCH)])
              for t in S.BACKGROUNDS}
    for t, m in logits.items():
        np.save(os.path.join(out, f"logits-{t}.npy"), m)
    S.write_json(os.path.join(out, "labels.json"),
                 [{"label": l, "lemmas": classes[l]} for l in labels])
    S.write_json(os.path.join(out, "images.json"),
                 [{"lemma": l, "path": p, "mark": k, "class": own[l]} for l, p, k in rows])
    gl = S.glosses()
    prob = {t: S.softmax(m) for t, m in logits.items()}
    head = ["lemma", "mark", "gloss", "class", "p_dark", "p_light", "rank_dark", "rank_light",
            "sigmoid_dark", "sigmoid_light", "top_dark", "path"]
    with open(os.path.join(out, "svodka.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\t".join(head) + "\n")
        for r, (lemma, path, mark) in enumerate(rows):
            c = own[lemma]
            cells = [lemma, mark, gl.get(lemma, ""), labels[c]]
            st = {}
            for t in S.BACKGROUNDS:
                pr, lg = prob[t][r], logits[t][r]
                st[t] = (pr[c], int((pr > pr[c]).sum()) + 1, 1 / (1 + np.exp(-lg[c])))
            cells += [f"{st['dark'][0]:.4f}", f"{st['light'][0]:.4f}",
                      str(st["dark"][1]), str(st["light"][1]),
                      f"{st['dark'][2]:.4f}", f"{st['light'][2]:.4f}"]
            top = np.argsort(-prob["dark"][r])[:TOP]
            cells.append("; ".join(f"{labels[k]} {prob['dark'][r][k]:.3f}" for k in top))
            cells.append(path)
            f.write("\t".join(cells) + "\n")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "stop":
        open(os.path.join(sys.argv[2], "PAUSE"), "w").close()
        print("флаг PAUSE поставлен")
    elif len(sys.argv) == 3 and sys.argv[1] == "status":
        print(json.dumps(S.read_json(os.path.join(sys.argv[2], "progress.json")), ensure_ascii=False))
    elif len(sys.argv) == 3:
        run(sys.argv[1], sys.argv[2])
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()

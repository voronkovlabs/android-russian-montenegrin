"""Проверка принятых картинок классификатором SigLIP 2.

Каждая картинка из assets/pictures подаётся модели вместе со всеми словами,
у которых есть картинка, и получает вектор вероятностей по ним. Смотрим, какую
вероятность модель даёт «своему» слову, на каком оно месте и кто конкуренты.
Порогов здесь нет намеренно: только считаем, выводы потом.

Запуск — питоном ComfyUI (там torch с CUDA и transformers):

    C:/Users/svoro/projects/ComfyUI_windows_portable/python_embeded/python.exe \
        research/tools/classify_pictures.py

**Вместе с ComfyUI не работаем.** Если он запущен, скрипт сперва просит его
выгрузить модели (`POST /free`), иначе две модели не поместятся в видеопамять.

Метки — английские (`research/data/kartinki-en.tsv`), шаблон «a 3D clay icon
of …» под наш стиль. Леммы с одинаковым английским названием — один класс
(`baba`/`baka`, `lift`/`dizalo`): различать их по картинке нечем.

Картинки прозрачные, а модель прозрачности не знает, поэтому фон заливается
цветом темы приложения — два прогона, тёмный и светлый (`ui/Theme.kt`).

Выход — research/data/klassifikator/: сырые логиты (картинки × классы) на обе
темы, описание классов и картинок, сводка svodka.tsv.
"""
import json
import os
import sys
import urllib.request
from collections import OrderedDict

import numpy as np
import torch
from PIL import Image
from transformers import AutoModel, AutoProcessor

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PICS = os.path.join(ROOT, "src", "app", "src", "main", "assets", "pictures")
WORDS = os.path.join(ROOT, "src", "app", "src", "main", "assets", "vocab", "words.json")
NAMES = os.path.join(ROOT, "research", "data", "kartinki-en.tsv")
OUT = os.path.join(ROOT, "research", "data", "klassifikator")
MODEL = r"C:\Users\svoro\projects\ComfyUI_windows_portable\ComfyUI\models\siglip2-giant-opt-patch16-384"

TEMPLATE = "a 3D clay icon of {}"
BACKGROUNDS = {"dark": (0x0B, 0x12, 0x20), "light": (0xF1, 0xF6, 0xFB)}
BATCH = 32
TOP = 5


def free_comfy():
    """ComfyUI держит модели в видеопамяти — просим отпустить, если он жив."""
    try:
        req = urllib.request.Request(
            "http://127.0.0.1:8188/free",
            data=json.dumps({"unload_models": True, "free_memory": True}).encode(),
            headers={"Content-Type": "application/json"},
        )
        urllib.request.urlopen(req, timeout=5).read()
        print("ComfyUI: модели выгружены")
    except Exception:
        print("ComfyUI не отвечает — видеопамять свободна")


def load_classes():
    names = [l.rstrip("\n").split("\t") for l in open(NAMES, encoding="utf-8") if l.strip()]
    classes = OrderedDict()  # английская метка -> леммы
    for lemma, en in names:
        classes.setdefault(en, []).append(lemma)
    labels = list(classes)
    own = {lemma: labels.index(en) for lemma, en in names}
    return labels, classes, own


def flatten(path, rgb):
    im = Image.open(path).convert("RGBA")
    bg = Image.new("RGBA", im.size, rgb + (255,))
    return Image.alpha_composite(bg, im).convert("RGB")


def main():
    free_comfy()
    labels, classes, own = load_classes()
    gloss = {w["id"]: w.get("gloss", "") for w in json.load(open(WORDS, encoding="utf-8"))["words"]}
    images = sorted(f[:-5] for f in os.listdir(PICS) if f.endswith(".webp"))
    missing = [i for i in images if i not in own]
    if missing:
        sys.exit(f"нет английского названия: {missing}")
    print(f"картинок {len(images)}, классов {len(labels)}")

    dev = "cuda"
    model = AutoModel.from_pretrained(MODEL, torch_dtype=torch.float16).to(dev).eval()
    proc = AutoProcessor.from_pretrained(MODEL)

    with torch.no_grad():
        txt = []
        for i in range(0, len(labels), BATCH):
            chunk = [TEMPLATE.format(l) for l in labels[i:i + BATCH]]
            t = proc(text=chunk, padding="max_length", max_length=64, return_tensors="pt").to(dev)
            e = model.get_text_features(**t)
            e = e.pooler_output if hasattr(e, "pooler_output") else e
            txt.append(torch.nn.functional.normalize(e.float(), dim=-1))
        txt = torch.cat(txt)
        scale = model.logit_scale.exp().float()
        bias = model.logit_bias.float()

        logits = {}
        for theme, rgb in BACKGROUNDS.items():
            rows = []
            for i in range(0, len(images), BATCH):
                ims = [flatten(os.path.join(PICS, n + ".webp"), rgb) for n in images[i:i + BATCH]]
                p = proc(images=ims, return_tensors="pt").to(dev)
                e = model.get_image_features(pixel_values=p["pixel_values"].half())
                e = e.pooler_output if hasattr(e, "pooler_output") else e
                e = torch.nn.functional.normalize(e.float(), dim=-1)
                rows.append((e @ txt.T * scale + bias).cpu())
                print(f"\r{theme}: {min(i + BATCH, len(images))}/{len(images)}", end="")
            print()
            logits[theme] = torch.cat(rows).numpy().astype(np.float32)
        print(f"видеопамять, пик: {torch.cuda.max_memory_allocated() / 2**30:.1f} ГБ")

    os.makedirs(OUT, exist_ok=True)
    for theme, m in logits.items():
        np.save(os.path.join(OUT, f"logits-{theme}.npy"), m)
    json.dump([{"label": l, "lemmas": classes[l]} for l in labels],
              open(os.path.join(OUT, "labels.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    json.dump([{"lemma": n, "class": own[n]} for n in images],
              open(os.path.join(OUT, "images.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    def softmax(m):
        m = m - m.max(axis=1, keepdims=True)
        e = np.exp(m)
        return e / e.sum(axis=1, keepdims=True)

    prob = {t: softmax(m) for t, m in logits.items()}
    head = ["lemma", "gloss", "class", "p_dark", "p_light", "rank_dark", "rank_light",
            "sigmoid_dark", "sigmoid_light", "top_dark"]
    with open(os.path.join(OUT, "svodka.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\t".join(head) + "\n")
        for r, n in enumerate(images):
            c = own[n]
            cells = [n, gloss.get(n, ""), labels[c]]
            stats = {}
            for t in ("dark", "light"):
                pr, lg = prob[t][r], logits[t][r]
                stats[t] = (pr[c], int((pr > pr[c]).sum()) + 1, 1 / (1 + np.exp(-lg[c])))
            cells += [f"{stats['dark'][0]:.4f}", f"{stats['light'][0]:.4f}",
                      str(stats["dark"][1]), str(stats["light"][1]),
                      f"{stats['dark'][2]:.4f}", f"{stats['light'][2]:.4f}"]
            top = np.argsort(-prob["dark"][r])[:TOP]
            cells.append("; ".join(f"{labels[k]} {prob['dark'][r][k]:.3f}" for k in top))
            f.write("\t".join(cells) + "\n")
    print("готово:", OUT)


if __name__ == "__main__":
    main()

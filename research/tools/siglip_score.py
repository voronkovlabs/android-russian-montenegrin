"""Общее для оценки картинок SigLIP 2: классы, модель, остановка, прогресс.

Используют `classify_pictures.py` (калибровка на принятых и отвергнутых) и
`picture_pipeline.py` (конвейер для новых слов).

Три правила, общие для всех процедур (решение владельца):

* **ComfyUI и SigLIP не работают вместе** — перед загрузкой модели ComfyUI
  просят выгрузить свои (`free_comfy`);
* **любой шаг останавливается и продолжается.** Флаг `PAUSE` в рабочем каталоге
  проверяется между батчами; процедура дописывает начатое, отпускает
  видеопамять и выходит. Повторный запуск продолжает с того же места;
* **прогресс читается в любой момент** — `progress.json` рядом с состоянием,
  пишется атомарно после каждой единицы работы.
"""
import hashlib
import json
import os
import time
import urllib.request
from collections import OrderedDict

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ASSETS = os.path.join(ROOT, "src", "app", "src", "main", "assets")
PICS = os.path.join(ASSETS, "pictures")
WORDS = os.path.join(ASSETS, "vocab", "words.json")
NAMES = os.path.join(ROOT, "research", "data", "kartinki-en.tsv")
MODEL = r"C:\Users\svoro\projects\ComfyUI_windows_portable\ComfyUI\models\siglip2-giant-opt-patch16-384"
COMFY = "http://127.0.0.1:8188"

TEMPLATE = "a 3D clay icon of {}"
BACKGROUNDS = {"dark": (0x0B, 0x12, 0x20), "light": (0xF1, 0xF6, 0xFB)}
BATCH = 32


# ---------- файлы ----------

def write_json(path, obj):
    """Атомарно: убитый посреди записи процесс не оставит половину файла."""
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, indent=1)
    os.replace(tmp, path)


def read_json(path, default=None):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (FileNotFoundError, json.JSONDecodeError):
        return default


class Progress:
    """`progress.json`: фаза, сделано из всего, темп, ETA, последняя единица."""

    def __init__(self, workdir, phase, total, done=0):
        self.path = os.path.join(workdir, "progress.json")
        self.phase, self.total, self.done = phase, total, done
        self.start, self.start_done = time.time(), done
        self.update(None)

    def update(self, last, done=None, paused=False):
        if done is not None:
            self.done = done
        el = time.time() - self.start
        rate = (self.done - self.start_done) / el * 60 if el > 1 else 0.0
        left = self.total - self.done
        write_json(self.path, {
            "phase": self.phase, "done": self.done, "total": self.total,
            "per_min": round(rate, 1),
            "eta_min": round(left / rate, 1) if rate > 0 else None,
            "last": last, "paused": paused,
            "updated": time.strftime("%Y-%m-%d %H:%M:%S"),
        })


def paused(workdir):
    return os.path.exists(os.path.join(workdir, "PAUSE"))


# ---------- ComfyUI ----------

def _post(path, body):
    req = urllib.request.Request(COMFY + path, data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"})
    return urllib.request.urlopen(req, timeout=10).read()


def free_comfy(clear_queue=False):
    """Просит ComfyUI отпустить видеопамять; молчит, если он не запущен."""
    try:
        if clear_queue:
            _post("/queue", {"clear": True})
            _post("/interrupt", {})
        _post("/free", {"unload_models": True, "free_memory": True})
        return True
    except Exception:
        return False


# ---------- классы ----------

def load_classes(names=NAMES):
    """Классы — английские названия; одинаковое название = один класс."""
    rows = [l.rstrip("\n").split("\t") for l in open(names, encoding="utf-8") if l.strip()]
    classes = OrderedDict()
    for lemma, en in rows:
        classes.setdefault(en, []).append(lemma)
    labels = list(classes)
    index = {l: i for i, l in enumerate(labels)}
    own = {lemma: index[en] for lemma, en in rows}
    return labels, classes, own


def glosses():
    return {w["id"]: w.get("gloss", "") for w in json.load(open(WORDS, encoding="utf-8"))["words"]}


# ---------- модель ----------

class Scorer:
    """SigLIP 2 в fp16; эмбеддинги меток считаются один раз и кэшируются на диск."""

    def __init__(self, labels, cache_dir):
        import torch
        from transformers import AutoModel, AutoProcessor
        self.torch = torch
        free_comfy()
        self.model = AutoModel.from_pretrained(MODEL, dtype=torch.float16).to("cuda").eval()
        self.proc = AutoProcessor.from_pretrained(MODEL)
        self.scale = self.model.logit_scale.exp().float().item()
        self.bias = self.model.logit_bias.float().item()
        self.txt = self._text(labels, cache_dir)

    def _text(self, labels, cache_dir):
        import numpy as np
        torch = self.torch
        key = hashlib.sha256(("\n".join(labels) + TEMPLATE).encode()).hexdigest()[:16]
        path = os.path.join(cache_dir, f"text-{key}.npy")
        if os.path.exists(path):
            return torch.from_numpy(np.load(path)).to("cuda")
        out = []
        with torch.no_grad():
            for i in range(0, len(labels), BATCH):
                chunk = [TEMPLATE.format(l) for l in labels[i:i + BATCH]]
                t = self.proc(text=chunk, padding="max_length", max_length=64,
                              return_tensors="pt").to("cuda")
                e = self.model.get_text_features(**t)
                e = getattr(e, "pooler_output", e)
                out.append(torch.nn.functional.normalize(e.float(), dim=-1))
        txt = torch.cat(out)
        np.save(path + ".tmp.npy", txt.cpu().numpy())
        os.replace(path + ".tmp.npy", path)
        return txt

    def logits(self, paths, rgb):
        """Логиты картинок × классов (numpy float32) на фоне `rgb`."""
        from PIL import Image
        torch = self.torch
        ims = []
        for p in paths:
            im = Image.open(p).convert("RGBA")
            bg = Image.new("RGBA", im.size, rgb + (255,))
            ims.append(Image.alpha_composite(bg, im).convert("RGB"))
        with torch.no_grad():
            px = self.proc(images=ims, return_tensors="pt")["pixel_values"].to("cuda").half()
            e = self.model.get_image_features(pixel_values=px)
            e = getattr(e, "pooler_output", e)
            e = torch.nn.functional.normalize(e.float(), dim=-1)
            return (e @ self.txt.T * self.scale + self.bias).cpu().numpy()

    def close(self):
        del self.model
        self.torch.cuda.empty_cache()


def softmax(m):
    import numpy as np
    m = m - m.max(axis=-1, keepdims=True)
    e = np.exp(m)
    return e / e.sum(axis=-1, keepdims=True)

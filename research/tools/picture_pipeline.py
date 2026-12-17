"""Конвейер картинок к словам: ComfyUI → SigLIP → четвёрка. Без ИИ.

ИИ пишет только промпты (`research/data/kartinki-prompty-novye.json`), остальное
делает этот скрипт:

1. `gen1`   — ComfyUI рисует по одной картинке на слово;
2. `score`  — ComfyUI выгружает модели, SigLIP оценивает всё неоценённое;
3. `gen6`   — словам, не прошедшим порог, ещё шесть картинок с новыми seed;
4. `score`  — оценка новых;
5. `pick`   — прошедшие порог идут одной картинкой, остальные — лучшими 4 из 7.

    python_embeded/python.exe research/tools/picture_pipeline.py run      # всё по порядку
    python_embeded/python.exe research/tools/picture_pipeline.py gen1|score|gen6|pick
    python_embeded/python.exe research/tools/picture_pipeline.py stop     # остановить, отдать видеопамять
    python_embeded/python.exe research/tools/picture_pipeline.py status   # прогресс одной строкой
    python_embeded/python.exe research/tools/picture_pipeline.py free     # только выгрузить ComfyUI
    python_embeded/python.exe research/tools/picture_pipeline.py redo     # переделка: 4 на слово и оценка

**Остановка и продолжение.** Состояние (`cand/state.json`) пишется атомарно
после каждой картинки и каждого батча оценки. `stop` кладёт `cand/PAUSE`:
ComfyUI-фаза снимает очередь, выгружает модели и выходит; SigLIP-фаза дописывает
батч, выгружает модель и выходит. Тот же запуск снимает флаг и продолжает.
Убийство процесса теряет не больше одной картинки: недописанный файл
распознаётся при чтении и рисуется заново.

**ComfyUI и SigLIP не вместе:** оценка начинается с `/free`, генерация — с
уже выгруженного SigLIP (он живёт только внутри своей фазы).

Порог — `RULE` ниже; выбран калибровкой на оценках владельца.
"""
import json
import os
import random
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(__file__))
import siglip_score as S  # noqa: E402

COMFY_OUT = r"C:\Users\svoro\projects\ComfyUI_windows_portable\ComfyUI\output"
# Переделка отвергнутого идёт тем же кодом, но в своей папке и со своими
# промптами: `KARTINKI_WORK=cand-redo KARTINKI_PROMPTS=…redo.json … redo`.
WORK = os.path.join(COMFY_OUT, "crnogorski", os.environ.get("KARTINKI_WORK", "cand"))
STATE = os.path.join(WORK, "state.json")
PROMPTS = os.environ.get("KARTINKI_PROMPTS") or os.path.join(S.ROOT, "research", "data", "kartinki-prompty-novye.json")

STYLE = ("Cute 3D clay style icon of {subject}, soft rounded shapes, smooth matte plasticine, "
         "gentle studio lighting, centered, isolated on a plain solid {bg} background, no text")
EXTRA = 6   # сколько догенерировать не прошедшим
KEEP = 4    # сколько показать владельцу
REDO = 4    # сколько рисовать каждому слову при переделке (`redo`)

# Прошла картинка, если своё слово в первых RANK по средней вероятности двух тем
# или эта вероятность не ниже P. Числа — из калибровки (kalibrovka/pravila.tsv).
RULE = {"rank": 3, "p": 1.01}


# ---------- состояние ----------

def load_state():
    return S.read_json(STATE, {"words": {}})


def save_state(st):
    S.write_json(STATE, st)


PARTS = os.path.join(S.ROOT, "research", "data", "prompty-parts")


def prompts():
    """Сведённый файл, а пока его нет — части, которые ИИ ещё дописывает.

    Читать части прямо можно: строки только добавляются, недописанная
    последняя строка пропускается и подхватится следующим запуском фазы.
    """
    pr = S.read_json(PROMPTS, {})
    if os.path.isdir(PARTS) and "KARTINKI_PROMPTS" not in os.environ:
        for name in sorted(os.listdir(PARTS)):
            for line in open(os.path.join(PARTS, name), encoding="utf-8"):
                try:
                    o = json.loads(line)
                    pr.setdefault(o["lemma"], {"subject": o["subject"], "bg": o.get("bg")})
                except (ValueError, KeyError):
                    pass
    return pr


# ---------- ComfyUI ----------

def workflow(prompt, prefix, seed):
    return {
        "1": {"class_type": "UNETLoader", "inputs": {"unet_name": "z_image_turbo_bf16.safetensors", "weight_dtype": "default"}},
        "2": {"class_type": "CLIPLoader", "inputs": {"clip_name": "qwen_3_4b.safetensors", "type": "lumina2", "device": "default"}},
        "3": {"class_type": "VAELoader", "inputs": {"vae_name": "ae.safetensors"}},
        "4": {"class_type": "ModelSamplingAuraFlow", "inputs": {"model": ["1", 0], "shift": 3}},
        "5": {"class_type": "CLIPTextEncode", "inputs": {"clip": ["2", 0], "text": prompt}},
        "6": {"class_type": "ConditioningZeroOut", "inputs": {"conditioning": ["5", 0]}},
        "7": {"class_type": "EmptySD3LatentImage", "inputs": {"width": 1024, "height": 1024, "batch_size": 1}},
        "8": {"class_type": "KSampler", "inputs": {
            "model": ["4", 0], "positive": ["5", 0], "negative": ["6", 0], "latent_image": ["7", 0],
            "seed": seed, "steps": 9, "cfg": 1.0,
            "sampler_name": "res_multistep", "scheduler": "simple", "denoise": 1.0}},
        "9": {"class_type": "VAEDecode", "inputs": {"samples": ["8", 0], "vae": ["3", 0]}},
        # BiRefNet даёт маску «1 = рисунок», JoinImageWithAlpha сам её переворачивает.
        "11": {"class_type": "LoadBackgroundRemovalModel", "inputs": {"bg_removal_name": "birefnet.safetensors"}},
        "12": {"class_type": "RemoveBackground", "inputs": {"bg_removal_model": ["11", 0], "image": ["9", 0]}},
        "13": {"class_type": "InvertMask", "inputs": {"mask": ["12", 0]}},
        "14": {"class_type": "JoinImageWithAlpha", "inputs": {"image": ["9", 0], "alpha": ["13", 0]}},
        "10": {"class_type": "SaveImage", "inputs": {"images": ["14", 0], "filename_prefix": prefix}},
    }


def comfy_generate(prompt, prefix, seed):
    body = json.dumps({"prompt": workflow(prompt, prefix, seed)}).encode()
    req = urllib.request.Request(f"{S.COMFY}/prompt", body, {"Content-Type": "application/json"})
    pid = json.load(urllib.request.urlopen(req))["prompt_id"]
    while True:
        h = json.load(urllib.request.urlopen(f"{S.COMFY}/history/{pid}"))
        if pid in h:
            if h[pid]["status"].get("status_str") == "error":
                raise RuntimeError(json.dumps(h[pid]["status"], ensure_ascii=False)[:500])
            for out in h[pid]["outputs"].values():
                for im in out.get("images", []):
                    return os.path.join(COMFY_OUT, im["subfolder"], im["filename"])
        time.sleep(0.5)


def webp_path(lemma, seed):
    return os.path.join(WORK, lemma, f"{seed}.webp")


def good(path):
    """Файл есть и читается целиком — убитый посреди записи процесс оставляет огрызок."""
    from PIL import Image
    try:
        with Image.open(path) as im:
            im.load()
        return True
    except Exception:
        return False


def gen_phase(phase, want):
    """Дорисовать каждому слову картинки до `want(слово) ` штук."""
    from PIL import Image
    st, pr = load_state(), prompts()
    words = st["words"]
    for lemma in pr:
        words.setdefault(lemma, {"seeds": [], "scores": {}})
    jobs = [(l, want(l, w) - len(w["seeds"])) for l, w in words.items() if l in pr]
    jobs = [(l, n) for l, n in jobs if n > 0]
    total = sum(n for _, n in jobs)
    prog = S.Progress(WORK, phase, total)
    done = 0
    for lemma, n in jobs:
        w = words[lemma]
        p = pr[lemma]
        prompt = STYLE.format(subject=p["subject"], bg=p.get("bg") or "dark teal")
        for _ in range(n):
            if S.paused(WORK):
                S.free_comfy(clear_queue=True)
                prog.update(lemma, paused=True)
                print("\nпауза: очередь снята, ComfyUI выгружен")
                return False
            seed = random.randint(0, 2**32 - 1)
            os.makedirs(os.path.join(WORK, lemma), exist_ok=True)
            try:
                png = comfy_generate(prompt, f"crnogorski/cand/{lemma}/s{seed}", seed)
            except Exception as e:
                if S.paused(WORK):   # `stop` прервал текущую картинку — это пауза, не сбой
                    S.free_comfy(clear_queue=True)
                    prog.update(lemma, paused=True)
                    print("\nпауза: текущая картинка прервана, ComfyUI выгружен")
                    return False
                print(f"\nОШИБКА {lemma}: {e}")
                return False
            dst = webp_path(lemma, seed)
            Image.open(png).convert("RGBa").resize((256, 256), Image.LANCZOS).convert("RGBA") \
                .save(dst + ".tmp", "WEBP", quality=80, method=6)
            os.replace(dst + ".tmp", dst)
            w["seeds"].append(seed)
            w["prompt"] = prompt
            save_state(st)
            done += 1
            prog.update(f"{lemma}:{seed}", done=done)
            print(f"\r{phase} {done}/{total} {lemma}", end="", flush=True)
    print()
    return True


# ---------- SigLIP ----------

def passed(sc):
    return sc["rank"] <= RULE["rank"] or sc["p"] >= RULE["p"]


def score_phase():
    import numpy as np
    st = load_state()
    words = st["words"]
    todo = [(l, s) for l, w in words.items() for s in w["seeds"] if str(s) not in w["scores"]]
    prog = S.Progress(WORK, "score", len(todo))
    if not todo:
        return True
    labels, _, own = S.load_classes()
    scorer = S.Scorer(labels, WORK)
    try:
        for i in range(0, len(todo), S.BATCH):
            if S.paused(WORK):
                prog.update(todo[i][0], paused=True)
                print("\nпауза: SigLIP выгружен")
                return False
            batch = [(l, s) for l, s in todo[i:i + S.BATCH] if good(webp_path(l, s))]
            for l, s in todo[i:i + S.BATCH]:
                if (l, s) not in batch:          # огрызок — нарисуется заново
                    words[l]["seeds"].remove(s)
            if batch:
                paths = [webp_path(l, s) for l, s in batch]
                prob = (S.softmax(scorer.logits(paths, S.BACKGROUNDS["dark"])) +
                        S.softmax(scorer.logits(paths, S.BACKGROUNDS["light"]))) / 2
                for r, (l, s) in enumerate(batch):
                    c = own[l]
                    top = np.argsort(-prob[r])[:5]
                    words[l]["scores"][str(s)] = {
                        "p": round(float(prob[r][c]), 5),
                        "rank": int((prob[r] > prob[r][c]).sum()) + 1,
                        "top": [[labels[k], round(float(prob[r][k]), 4)] for k in top],
                    }
            save_state(st)
            prog.update(todo[min(i + S.BATCH, len(todo)) - 1][0], done=min(i + S.BATCH, len(todo)))
            print(f"\rscore {min(i + S.BATCH, len(todo))}/{len(todo)}", end="", flush=True)
        print()
    finally:
        scorer.close()
    return True


def first_passed(w):
    s = w["seeds"][0] if w["seeds"] else None
    sc = w["scores"].get(str(s)) if s is not None else None
    return sc is not None and passed(sc)


def pick_phase():
    st = load_state()
    n1 = n4 = 0
    for w in st["words"].values():
        if not w["seeds"] or any(str(s) not in w["scores"] for s in w["seeds"]):
            w.pop("show", None)
            continue
        if first_passed(w):
            w["show"] = [w["seeds"][0]]
            n1 += 1
        elif len(w["seeds"]) >= 1 + EXTRA:
            w["show"] = sorted(w["seeds"], key=lambda s: -w["scores"][str(s)]["p"])[:KEEP]
            n4 += 1
    save_state(st)
    S.Progress(WORK, "pick", n1 + n4, n1 + n4)
    print(f"одной картинкой {n1}, четвёркой {n4}")
    return True


def want1(lemma, w):
    return 1


def want4(lemma, w):
    return REDO


def want7(lemma, w):
    return 1 if (not w["seeds"] or str(w["seeds"][0]) not in w["scores"] or first_passed(w)) else 1 + EXTRA


def status():
    p = S.read_json(os.path.join(WORK, "progress.json"), {})
    st = load_state()["words"]
    total = len(prompts())
    drawn = sum(len(w["seeds"]) for w in st.values())
    scored = sum(len(w["scores"]) for w in st.values())
    shown = sum(1 for w in st.values() if w.get("show"))
    print(f"фаза {p.get('phase')}: {p.get('done')}/{p.get('total')}, {p.get('per_min')}/мин, "
          f"ETA {p.get('eta_min')} мин, пауза {p.get('paused')}, обновлено {p.get('updated')}")
    print(f"слов с промптом {total}, картинок {drawn}, оценено {scored}, готово к проверке {shown}")
    try:
        import subprocess
        print("видеопамять:", subprocess.run(["nvidia-smi", "--query-gpu=memory.used,memory.total",
                                              "--format=csv,noheader"], capture_output=True, text=True).stdout.strip())
    except Exception:
        pass


def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    os.makedirs(WORK, exist_ok=True)
    if cmd == "stop":
        open(os.path.join(WORK, "PAUSE"), "w").close()
        print("флаг PAUSE поставлен; если конвейер не запущен — выгружаю ComfyUI:", S.free_comfy(True))
        return
    if cmd == "status":
        return status()
    if cmd == "free":
        print("ComfyUI выгружен" if S.free_comfy() else "ComfyUI не отвечает")
        return
    pause = os.path.join(WORK, "PAUSE")
    if os.path.exists(pause):
        os.remove(pause)
    steps = {"gen1": lambda: gen_phase("gen1", want1), "score": score_phase,
             "gen6": lambda: gen_phase("gen6", want7), "pick": pick_phase,
             "gen4": lambda: gen_phase("gen4", want4)}
    if cmd in steps:
        steps[cmd]()
    elif cmd == "redo":           # переделка: сразу четыре на слово, без порога
        for name in ("gen4", "score"):
            if not steps[name]():
                return
    elif cmd in ("run", "resume"):
        for name in ("gen1", "score", "gen6", "score", "pick"):
            if not steps[name]():
                return
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()

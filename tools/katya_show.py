# -*- coding: utf-8 -*-
"""Показать Катин урок целиком — так, как его проверяет Катя.

    python tools/katya_show.py k59            # готовый урок из генератора
    python tools/katya_show.py черновик.py    # черновик: кусок кода с L.append(...)

Черновик — обычный питон, исполняется после всех уроков генератора, поэтому
в нём доступны new, pick, gaps, S4, TENSES_* и прочее. Примеры к новым словам
черновика можно положить прямо в него, пока урок не утверждён:

    DRAFT_EXAMPLES = {'šetati': ('Ja šetam po gradu.', 'Я гуляю по городу.')}

Файлов скрипт не пишет. Печатает каждое задание с номером, меткой, всеми
вариантами (верный отмечен ✓), подсказкой, плашками, пояснением и примером,
а в конце — счёт по правилам курса и предупреждения.
"""
import io, os, re, sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
HERE = os.path.dirname(os.path.abspath(__file__))
GEN = os.path.join(HERE, 'katya_lessons.py')
MARK = '# Убраны по жалобам Кати 170, 171'

src = open(GEN, encoding='utf-8').read()
src = src[:src.index(MARK)]  # всё до записи файлов
env = {'__file__': GEN, '__name__': 'katya_show'}
exec(compile(src, GEN, 'exec'), env)
L = env['L']
before = len(L)

arg = sys.argv[1]
if arg.endswith('.py'):
    exec(compile(open(arg, encoding='utf-8').read(), arg, 'exec'), env)
    show = L[before:]
    if not show:
        sys.exit('в черновике нет L.append(...)')
else:
    show = [l for l in L if l['id'] == arg]
    if not show:
        sys.exit('нет урока ' + arg)

EXAMPLES = {}
with open(os.path.join(HERE, 'katya_examples.tsv'), encoding='utf-8') as f:
    for line in f:
        if line.strip():
            l, w, me, ru = line.rstrip('\n').split('|')
            EXAMPLES[(l, w)] = (me, ru)
for w, ex in env.get('DRAFT_EXAMPLES', {}).items():
    for les in show:
        EXAMPLES.setdefault((les['id'], w), ex)

NEW_LABELS = ('Новое слово', 'Новый глагол', 'Новое выражение')
TYPES = {
    'choice': 'Выбор', 'word_bank': 'Плашки', 'gaps': 'Заполни пропуски',
    'match': 'Пары', 'speaking': 'Произнеси', 'repeat': 'Повтори на слух',
}
LAT = re.compile(r"[a-zčćšžđ]+", re.I)
CYR = re.compile(r'[а-яё]', re.I)


def strings(x):
    if isinstance(x, str):
        yield x
    elif isinstance(x, dict):
        for v in x.values():
            yield from strings(v)
    elif isinstance(x, (list, tuple)):
        for v in x:
            yield from strings(v)


def known_words(upto):
    """Латинские слова всех уроков до upto включительно (по порядку генератора)."""
    seen = set()
    for les in L:
        for s in strings(les['ex']):
            if not CYR.search(s):
                seen.update(w.lower() for w in LAT.findall(s))
        for me, _ in les['words']:
            seen.update(w.lower() for w in LAT.findall(me))
        if les is upto:
            break
    return seen


def kind(e):
    t = TYPES.get(e['type'], e['type'])
    if e.get('byEar'):
        t += ' на слух'
    if e['type'] == 'word_bank' and not e.get('byEar') and CYR.search(e['answer']):
        t += ' (на русский)'
    return t


def render(les):
    print('=' * 72)
    print('%s — %s   [%s]' % (les['id'], les['title'], les.get('section', 'Раздел 1')))
    if les['words']:
        print('Новые слова: ' + '; '.join('%s — %s' % w for w in les['words']))
    print('=' * 72)
    warn = []
    phrases = [s for e in les['ex'] for s in strings(e) if not CYR.search(s)]
    known = known_words(les)
    for i, e in enumerate(les['ex'], 1):
        eid = '%se%02d' % (les['id'], i)
        label = e.get('label', '')
        print('\n%d. %s%s   (%s)' % (i, kind(e), ' · ' + label if label else '', eid))
        t = e['type']
        if t == 'choice':
            print('   ' + e['prompt'])
            for o in e['options']:
                print('   %s %s' % ('✓' if o == e['answer'] else '·', o))
            if e['answer'] not in e['options']:
                warn.append('%d: верного ответа нет среди вариантов' % i)
        elif t == 'word_bank':
            if e.get('byEar'):
                print('   звучит: ' + e['answer'])
                print('   перевод: ' + e['prompt'])
            else:
                print('   ' + e['prompt'])
                print('   ответ: ' + e['answer'])
            print('   плашки: ' + ' | '.join(e['bank']))
            if e.get('also'):
                print('   тоже верно: ' + ' / '.join(e['also']))
            # плашки бывают и по нескольку слов, регистр не в счёт — сверяем по склейке
            glued = ' '.join(e['bank']).lower().split()
            miss = [w for w in re.findall(r"[\w-]+", e['answer'].lower()) if w not in glued]
            if miss:
                warn.append('%d: нет плашек для %s' % (i, miss))
        elif t == 'gaps':
            print('   ' + e['title'])
            for r in e['rows']:
                filled = r['text']
                for a in r['answers']:
                    filled = filled.replace('___', '[' + a + ']', 1)
                print('   %s   — %s' % (filled, r['ru']))
            print('   ловушки: ' + ' | '.join(e['decoys']))
        elif t == 'match':
            for p in e['pairs']:
                print('   %s — %s' % (p['ru'], p['me']))
        elif t in ('speaking', 'repeat'):
            print('   ' + e['phrase'])
            print('   перевод: ' + e['translation'])
        else:
            print('   ' + repr(e))
        if e.get('hint'):
            print('   подсказка: ' + e['hint'])
        if e.get('explanation'):
            print('   пояснение: ' + e['explanation'])
        if label in NEW_LABELS:
            ex = EXAMPLES.get((les['id'], e['prompt']))
            if not ex:
                print('   пример: —')
                warn.append('%d: нет примера к «%s»' % (i, e['prompt']))
            else:
                print('   пример: %s — %s' % ex)
                unknown = sorted({w for w in LAT.findall(ex[0]) if w.lower() not in known})
                if unknown:
                    warn.append('%d: в примере незнакомые слова %s' % (i, unknown))
                low = ex[0].lower().rstrip('.!?')
                if any(low in p.lower() for p in phrases):
                    warn.append('%d: пример повторяет фразу урока' % i)

    ex = les['ex']
    n = len(ex)
    spoken = sum(e['type'] in ('speaking', 'repeat') for e in ex)
    banks = sum(e['type'] == 'word_bank' for e in ex)
    ru_banks = sum(e['type'] == 'word_bank' and not e.get('byEar') and bool(CYR.search(e['answer']))
                   for e in ex)
    rep = sum(e.get('label') == 'Повторение' for e in ex)
    print('\n' + '-' * 72)
    print('Заданий %d (нужно 25±2) · вслух %d (≥3) · плашек %d (~7, из них на русский %d)'
          ' · повторений %d' % (n, spoken, banks, ru_banks, rep))
    if not 23 <= n <= 27:
        warn.append('заданий %d, а нужно 23–27' % n)
    if spoken < 3:
        warn.append('заданий вслух меньше трёх')
    if les.get('section') == env.get('S4') and rep < 2:
        warn.append('в разделе 4 нужно 2–3 задания «Повторение»')
    for w in warn:
        print('⚠ ' + w)


for les in show:
    render(les)

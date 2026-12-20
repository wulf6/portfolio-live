#!/usr/bin/env python3
"""Týdenní kontrola dividend (GitHub Actions, sobota ráno). Zdroj: historie výplat z Yahoo Finance.

Zapíše dividends.json, který čte web i aplikace. `reg` je pravidelná výplata bez příplatků,
`last` poslední skutečná výplata. Snížení aplikace ukáže v Upozornění.
"""
import datetime as dt, json, pathlib, sys, time, urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / 'dividends.json'
# Příplatek chodí ve stejné částce jako základ: růst výplaty proto neznamená vyšší základ
COMBINED = {'PFLT', 'HTGC'}
KEEP_DAYS = 400


def fetch(ticker):
    err = None   # denní krok: při měsíčním Yahoo sloučí výplaty v jednom měsíci a základ zmizí
    for i in range(6):
        url = f'https://query{i % 2 + 1}.finance.yahoo.com/v8/finance/chart/{ticker}?range=2y&interval=1d&events=div%2Csplits'
        try:
            rq = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})
            with urllib.request.urlopen(rq, timeout=30) as r:
                res = json.load(r)['chart']['result'][0]
            ev = res.get('events') or {}
            day = lambda ts: dt.datetime.fromtimestamp(int(ts), dt.timezone.utc).date()
            pays = sorted((day(x['date']), float(x['amount'])) for x in (ev.get('dividends') or {}).values())
            return pays, [day(x['date']) for x in (ev.get('splits') or {}).values()]
        except Exception as e:
            err = e
            time.sleep(3 * (i + 1))
    raise RuntimeError(f'{ticker}: {err}')


def update(t, item, pays, splits, today):
    """Vrátí nový záznam titulu. Samostatné příplatky (MAIN, CSWC) se odliší podle velikosti."""
    pays = [(d, a) for d, a in pays if d <= today and a > 0]
    if not pays:
        return item
    if item is None:
        n = sum(1 for d, _ in pays if d > today - dt.timedelta(days=370))
        item = {'freq': 12 if n >= 9 else 4 if n >= 3 else 2 if n == 2 else 1, 'reg': pays[-1][1], 'last': pays[-1][1], 'ex': '', 'changes': []}
    it = {**item, 'changes': list(item['changes'])}
    if any(d > today - dt.timedelta(days=120) for d in splits):
        return it                                   # po štěpení akcií nejsou částky srovnatelné
    reg = it['reg']
    window = [p for p in pays if p[0] > pays[-1][0] - dt.timedelta(days=45)]
    normal = [p for p in window if p[1] >= reg * 0.5] or window   # malý samostatný příplatek není výplata
    month = normal[-1][0].strftime('%Y-%m')         # v měsíci může být základ i samostatný příplatek
    d, amount = min((p for p in normal if p[0].strftime('%Y-%m') == month), key=lambda p: abs(p[1] - reg))
    # Na konci čtvrtletí může být příplatek přičtený; vezmi pak výplatu nejbližší základu
    if amount > reg * 1.15 and t not in COMBINED and len(normal) > 1:
        d, amount = min(normal, key=lambda p: abs(p[1] - reg))
    if d.isoformat() <= it['ex']:
        return it
    last = it['last']
    new_reg, kind = reg, None
    if amount < reg * 0.97:
        new_reg, kind = amount, 'cut'
    elif t in COMBINED and amount < last * 0.95:
        kind = 'less'                               # klesl jen příplatek nebo část výplaty
    elif amount > reg * 1.002 and amount <= reg * 1.15 and t not in COMBINED:
        new_reg, kind = amount, 'raise'
    elif amount > reg * 1.15 and t not in COMBINED:
        prev = [a for dd, a in pays if dd < d][-1:]
        if prev and abs(prev[0] - amount) < amount * 0.02:
            new_reg, kind = amount, 'raise'         # velké zvýšení platí až po druhé stejné výplatě
    if kind:
        it['changes'].append({'date': d.isoformat(), 'type': kind, 'from': round(last if kind == 'less' else reg, 4), 'to': round(amount, 4)})
    it.update(reg=round(new_reg, 5), last=round(amount, 5), ex=d.isoformat())
    old = (today - dt.timedelta(days=KEEP_DAYS)).isoformat()
    it['changes'] = [c for c in it['changes'] if c['date'] >= old]
    return it


def main():
    today = dt.datetime.now(dt.timezone.utc).date()
    data = json.loads(OUT.read_text(encoding='utf-8'))
    tickers = set(data['items'])
    try:   # nové tituly z portfolia, pokud data nejsou zašifrovaná
        tickers |= set(json.loads((ROOT / 'data.json').read_text(encoding='utf-8')).get('tickers') or [])
    except Exception:
        pass
    failed = []
    for t in sorted(tickers):
        if not t.replace('.', '').replace('-', '').isalnum():
            continue
        try:
            pays, splits = fetch(t)
            it = update(t, data['items'].get(t), pays, splits, today)
            if it:
                it['checked'] = today.isoformat()
                data['items'][t] = it
                print(t, it['reg'], 'x', it['freq'], '| poslední', it['last'], it['ex'], '|', it['changes'][-1:] or '')
        except Exception as e:
            failed.append(t)
            print('CHYBA', e, file=sys.stderr)
        time.sleep(1)
    if len(failed) == len(tickers):
        sys.exit('Nepodařilo se načíst žádný titul')
    data['updated'] = today.isoformat()
    OUT.write_text(json.dumps(data, ensure_ascii=False, indent=1) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()

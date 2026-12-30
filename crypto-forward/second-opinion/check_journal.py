"""Works out a C2 journal again from its prices alone, written apart from the Java program (docs/CRYPTO-C2-FORWARD.md).
Usage: check_journal.py journal.jsonl"""
import json, math, sys
from datetime import date, datetime, timedelta
from decimal import Decimal, ROUND_DOWN

FEE = {'KRAKEN': .008, 'BINANCE': .001}
PAST = {'PAST': (.001, .0005), 'PAST_DOUBLED': (.002, .001)}
one = timedelta(1)
close, source, books, bad, counted = {}, {}, {}, [], {'DECISION': 0, 'FILL': 0, 'DAY': 0}
D = date.fromisoformat
def at(t): return datetime.fromisoformat(t[:26].rstrip('Z') + '+00:00')

def near(a, b): return a == b or abs(a - b) <= 1e-9 * max(1, abs(a), abs(b))
def say(e, text): bad.append(f"{e['id']}: {text}")
def last_close(v, c, d):
    while close.get((v, c, d)) is None: d -= one
    return close[v, c, d]

for line in open(sys.argv[1]):
    e = json.loads(line); x = e['data']; kind = e['type']; day = D(x['day']) if 'day' in x else None
    if e['id'] in source: say(e, 'twice')
    source[e['id']] = e
    if 'book' in x:
        v, model, name = x['book'].split('.'); share = int(name[3:]) / 100
        b = books.setdefault(x['book'], {'cash': 1000., 'BTC': 0., 'ETH': 0., 'order': {}, 'sale': None})
    if kind == 'CLOSE': close[x['venue'], x['coin'], day] = x.get('close')
    elif kind == 'DECISION':
        counted[kind] += 1; c = x['coin']; y = day - one; now = close[v, c, y]; held = b[c] > 0
        before = [close.get((v, c, y - i * one)) for i in range(1, 21)]
        if now is None: want = 'NO DECISION'
        elif held: want = 'SELL' if all(now < p for p in before[:10] if p is not None) else 'HOLD'
        else: want = 'BUY' if None not in before and all(now > p for p in before) else 'WAIT'
        if want != x['action']: say(e, f"journal {x['action']}, here {want}")
        if want in ('BUY', 'SELL'): b['order'][c] = (day, want)
        worth = b['cash'] + sum(b[k] * last_close(v, k, y) for k in ('BTC', 'ETH') if b[k])
        if not near(worth, x['account']): say(e, 'account')
        if want == 'BUY': b['target'] = {**b.get('target', {}), c: worth * share / 2}
    elif kind == 'MISS':
        if b['order'].pop(x['coin'], (None,))[0] != day: say(e, 'a miss without an order')
    elif kind == 'FILL':
        counted[kind] += 1; c = x['coin']; p = source[x['source']]['data']; buy = x['side'] == 'BUY'
        if b['order'].pop(c, None) != (day, x['side']): say(e, 'a fill without its order')
        if (p['venue'], p['coin'], p['day']) != (v, c, x['day']): say(e, 'a price of another market, coin or day')
        money = min(b['target'][c], b['cash']) if buy else 0
        if model in PAST:
            fee, gap = PAST[model]; price = p['open'] * (1 + gap if buy else 1 - gap)
            if not x['day'] + 'T01' <= p['time'] < x['day'] + 'T24': say(e, 'hour')
            coins = math.floor(money / (1 + fee) / price * 1e6 + 1e-9) / 1e6
        else:
            times = 2 if model == 'QUOTE_STRESS' else 1; fee = FEE[v] * times; mid = (p['bid'] + p['ask']) / 2
            price = mid + (1 if buy else -1) * (p['ask'] - p['bid']) / 2 * times
            if not p['valid'] or p['bid'] >= p['ask'] or not x['day'] + 'T01' <= p['asked'] < x['day'] + 'T24': say(e, 'a quote that must not be used')
            step = Decimal(source[f"LIMITS|{v}|{c}|{x['day']}"]['data']['step'])
            coins = float((Decimal(repr(money / (1 + fee) / price)) / step).to_integral_value(ROUND_DOWN) * step)
            if buy and b['cash'] + 1e-9 < b['target'][c] and any(o[1] == 'SELL' for o in b['order'].values()): say(e, 'a purchase that had to wait for a sale')
            if buy and b['sale'] and at(p['asked']) < b['sale'][0] and b['sale'][1] < b['target'][c]: say(e, 'a purchase with money that came after its price')
            if p['askSize' if buy else 'bidSize'] < (coins if buy else b[c]): say(e, 'fewer coins offered')
        if not buy: coins = b[c]
        if not buy: b['sale'] = (at(x['time']), b['cash'])
        value = coins * price; b['cash'] += -value * (1 + fee) if buy else value * (1 - fee); b[c] = coins if buy else 0.
        for k, w in (('coins', coins), ('paid', price), ('fee', value * fee), ('cash', b['cash'])):
            if not near(w, x[k]): say(e, f'{k}: journal {x[k]}, here {w}')
        if b['cash'] < -1e-9: say(e, 'more spent than there was')
    elif kind == 'SKIP':
        p = source[x['source']]['data']; small = p['askSize' if x['side'] == 'BUY' else 'bidSize']
        if b['order'].get(x['coin']) != (day, x['side']) or not p['valid'] or small != x['offered'] or not small < x['needed']: say(e, 'a rejection that was not one')
        counted['SKIP'] = counted.get('SKIP', 0) + 1
    elif kind == 'DAY':
        counted[kind] += 1; worth = b['cash'] + sum(b[k] * last_close(v, k, day) for k in ('BTC', 'ETH') if b[k])
        if not near(worth, x['equity']): say(e, f"equity: journal {x['equity']}, here {worth}")
print(counted, 'all the same' if not bad else f'{len(bad)} PROBLEMS')
print('\n'.join(bad[:20])); sys.exit(bool(bad))

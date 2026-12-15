"""Corner Pro · importa audios generados en ElevenLabs por lotes (varias frases en un audio, separadas por silencios).
Descarga cada lote, lo corta por los silencios largos y guarda cada frase en voz/gabo/. Lo ejecuta el proceso «Voz (lotes)»."""
import json, os, re, sys, hashlib, subprocess, tempfile, urllib.request
BASE = os.path.dirname(os.path.abspath(__file__)); OUT = os.path.join(BASE, 'gabo'); os.makedirs(OUT, exist_ok=True)

def tramos(path, total, n):
    """Corta por los n-1 silencios más largos (las pausas de 1,5 s entre frases), que siempre son más largos que las pausas dentro de una frase."""
    r = subprocess.run(['ffmpeg', '-hide_banner', '-i', path, '-af', 'silencedetect=noise=-40dB:d=0.35', '-f', 'null', '-'], capture_output=True, text=True).stderr
    ss = [float(x) for x in re.findall(r'silence_start: ([\d.]+)', r)]
    se = [float(x) for x in re.findall(r'silence_end: ([\d.]+)', r)]
    sil = [(a, se[i] if i < len(se) else total) for i, a in enumerate(ss)]
    voz0 = sil[0][1] if sil and sil[0][0] < 0.05 else 0.0
    vozF = sil[-1][0] if sil and sil[-1][1] >= total - 0.05 else total
    inter = [x for x in sil if x[0] > voz0 + 0.01 and x[1] < vozF - 0.01]
    if len(inter) < n - 1: return None, inter
    inter.sort(key=lambda x: x[0] - x[1])
    cortes_sil = sorted(inter[:n - 1]); resto = inter[n - 1:]
    print(f'   separaciones: mín {min(b-a for a,b in cortes_sil):.2f}s · pausa interna más larga {max([b-a for a,b in resto] or [0]):.2f}s')
    cortes, t = [], voz0
    for a, b in cortes_sil:
        cortes.append((t, a)); t = b
    cortes.append((t, vozF))
    return cortes, inter

def duracion(path):
    return float(subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', path], capture_output=True, text=True).stdout.strip())

def main():
    lotes = json.load(open(os.path.join(BASE, 'lotes.json'), encoding='utf-8'))
    if not lotes:
        print('No hay lotes pendientes.'); return
    mpath = os.path.join(OUT, 'manifest.json')
    man = json.load(open(mpath, encoding='utf-8')) if os.path.exists(mpath) else {}
    clips = man.get('clips', {}); ok = malos = 0
    for L in lotes:
        tmp = tempfile.mktemp(suffix='.mp3')
        try:
            urllib.request.urlretrieve(L['url'], tmp)
        except Exception as e:
            print(f'Lote {L["n"]}: no se pudo descargar ({e})'); malos += 1; continue
        total = duracion(tmp); n = len(L['keys']); unir = L.get('unir', [])
        elegido, _ = tramos(tmp, total, n + len(unir))
        # Frases con una pausa interna larga («Descanso. Siguiente»): se vuelven a juntar sus dos trozos
        for i in sorted(unir, reverse=True):
            if elegido and i + 1 < len(elegido): elegido[i:i + 2] = [(elegido[i][0], elegido[i + 1][1])]
        if not elegido:
            print(f'Lote {L["n"]}: no cuadra; esas frases las dirá la voz del móvil'); malos += 1; continue
        print(f'Lote {L["n"]}: {n} frases')
        for key, (a, b) in zip(L['keys'], elegido):
            cid = hashlib.sha1(key.encode('utf-8')).hexdigest()[:10]
            a = max(0, a - 0.03); b = min(total, b + 0.06)
            subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-ss', f'{a:.3f}', '-to', f'{b:.3f}', '-i', tmp,
                            '-af', 'loudnorm=I=-14:TP=-1.5:LRA=11', '-ar', '44100', '-ac', '1', '-b:a', '96k', os.path.join(OUT, cid + '.mp3')], check=True)
            clips[key] = cid; ok += 1
            print(f'  {b-a:5.2f}s  {key}')
    for nombre, seg in (('_p1', 0.12), ('_p2', 0.35), ('_p3', 0.24)):
        subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-f', 'lavfi', '-i', 'anullsrc=r=44100:cl=mono', '-t', str(seg), '-b:a', '64k', os.path.join(OUT, nombre + '.mp3')], check=True)
    man.update({'voice': 'Gabo', 'voice_id': 'o0SveC0zgHFuCsEO3vHR', 'clips': clips})
    json.dump(man, open(mpath, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
    print(f'\n✅ {ok} frases importadas, {malos} lotes con problemas. Total en la app: {len(clips)}.')
    if ok == 0: sys.exit(1)

main()

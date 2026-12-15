"""Corner Pro · genera los audios de la voz con ElevenLabs.
Lo ejecuta el proceso «Voz» de GitHub (Actions). Lee voz/guion.json y deja los audios en voz/gabo/.
Solo genera las frases nuevas o cambiadas, para no gastar créditos de más."""
import json, os, re, sys, time, hashlib, subprocess, tempfile, urllib.request, urllib.parse, urllib.error

KEY = os.environ.get('ELEVENLABS_API_KEY', '').strip()
NOMBRE = (os.environ.get('VOZ_NOMBRE') or 'Gabo').strip()
REHACER = (os.environ.get('REHACER') or 'no').lower().startswith('s')
MODELO = 'eleven_multilingual_v2'
AJUSTES = {'stability': 0.5, 'similarity_boost': 0.8, 'style': 0.3, 'use_speaker_boost': True}
BASE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(BASE, 'gabo')
API = 'https://api.elevenlabs.io'

def fallo(msg):
    print('\n❌ ' + msg + '\n'); sys.exit(1)

def pedir(metodo, ruta, datos=None, binario=False):
    for intento in range(5):
        req = urllib.request.Request(API + ruta, method=metodo, headers={'xi-api-key': KEY, 'Content-Type': 'application/json', 'Accept': '*/*'},
                                     data=json.dumps(datos).encode() if datos is not None else None)
        try:
            with urllib.request.urlopen(req, timeout=90) as r:
                b = r.read()
                return b if binario else json.loads(b or b'{}')
        except urllib.error.HTTPError as e:
            cuerpo = e.read().decode('utf-8', 'replace')[:600]
            if e.code == 429 or e.code >= 500:
                time.sleep(3 + intento * 4); continue
            raise RuntimeError(f'HTTP {e.code}: {cuerpo}')
        except urllib.error.URLError:
            time.sleep(3 + intento * 4)
    raise RuntimeError('ElevenLabs no responde')

def explicar(err):
    t = str(err)
    if 'HTTP 401' in t: return 'La clave de ElevenLabs no vale o le faltan permisos (Text to Speech y Voices). Crea otra y cámbiala en el secreto ELEVENLABS_API_KEY.'
    if 'quota' in t.lower() or 'credits' in t.lower(): return 'No quedan créditos suficientes en ElevenLabs este mes.'
    if 'HTTP 402' in t or 'free' in t.lower() or 'subscription' in t.lower() or 'payment' in t.lower():
        return 'ElevenLabs no deja usar esta voz por API con el plan gratis. Con el plan Starter (1 $ el primer mes) funciona. Detalle: ' + t
    return t

def hablar(t):
    """Texto tal y como lo tiene que leer la voz (sin abreviaturas)."""
    t = re.sub(r"(\d+)\s*×\s*(\d+)'", r'\1 por \2 minutos', t)
    t = re.sub(r"\b1'", '1 minuto', t); t = re.sub(r"(\d+)'", r'\1 minutos', t)
    t = re.sub(r'(\d+)"', r'\1 segundos', t); t = re.sub(r'(\d+) s\b', r'\1 segundos', t)
    t = t.replace('%', ' por ciento').replace('  ', ' ')
    t = re.sub(r'(\d)-(\d)', r'\1, \2', t)
    t = t.strip()
    t = t[0].upper() + t[1:]
    if not re.search(r'[.!?…]$', t): t += '.'
    return t

def buscar_voz():
    if os.environ.get('VOZ_ID'): return os.environ['VOZ_ID'], NOMBRE
    mias = pedir('GET', '/v1/voices').get('voices', [])
    for v in mias:
        if v.get('name', '').lower().startswith(NOMBRE.lower()): return v['voice_id'], v['name']
    q = urllib.parse.urlencode({'search': NOMBRE, 'page_size': 50})
    pub = pedir('GET', '/v1/shared-voices?' + q).get('voices', [])
    pub = [v for v in pub if v.get('name', '').lower().startswith(NOMBRE.lower())]
    if not pub: fallo(f'No encuentro la voz «{NOMBRE}» en ElevenLabs. Añádela a «My Voices» o pon su Voice ID.')
    pub.sort(key=lambda v: (('deep' not in v['name'].lower()), v.get('language') != 'es'))
    v = pub[0]
    print('Voz de la biblioteca:', v['name'], v.get('language'), v.get('accent'))
    try:
        r = pedir('POST', f"/v1/voices/add/{v['public_owner_id']}/{v['voice_id']}", {'new_name': v['name']})
        return r.get('voice_id', v['voice_id']), v['name']
    except Exception as e:
        print('No se pudo añadir a «My Voices» (sigo con ella igualmente):', e)
        return v['voice_id'], v['name']

def limpiar(src, dst):
    """Quita el silencio del principio y del final e iguala el volumen."""
    f = ('silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.03,areverse,'
         'silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.05,areverse,'
         'loudnorm=I=-14:TP=-1.5:LRA=11')
    subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-i', src, '-af', f, '-ar', '44100', '-ac', '1', '-b:a', '96k', dst], check=True)

def silencio(dst, seg):
    subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-f', 'lavfi', '-i', 'anullsrc=r=44100:cl=mono', '-t', str(seg), '-b:a', '64k', dst], check=True)

def main():
    if not KEY: fallo('Falta el secreto ELEVENLABS_API_KEY en GitHub (Settings → Secrets and variables → Actions).')
    frases = json.load(open(os.path.join(BASE, 'guion.json'), encoding='utf-8'))['frases']
    os.makedirs(OUT, exist_ok=True)
    mpath = os.path.join(OUT, 'manifest.json')
    viejo = json.load(open(mpath, encoding='utf-8')) if os.path.exists(mpath) else {}
    try:
        vid, vname = buscar_voz()
    except Exception as e:
        fallo(explicar(e))
    misma = viejo.get('voice_id') == vid and not REHACER
    hecho = viejo.get('dicho', {}) if misma else {}
    clips, dicho, nuevos, gastado = {}, {}, 0, 0
    for i, f in enumerate(frases):
        texto = hablar(f['text'])
        cid = hashlib.sha1(f['key'].encode('utf-8')).hexdigest()[:10]
        dst = os.path.join(OUT, cid + '.mp3')
        if hecho.get(cid) == texto and os.path.exists(dst):
            clips[f['key']] = cid; dicho[cid] = texto; continue
        try:
            audio = pedir('POST', f'/v1/text-to-speech/{vid}?output_format=mp3_44100_128',
                          {'text': texto, 'model_id': MODELO, 'voice_settings': AJUSTES}, binario=True)
        except Exception as e:
            if nuevos == 0: fallo(explicar(e))
            print('⚠️  No se pudo generar «%s»: %s' % (texto, explicar(e))); break
        with tempfile.NamedTemporaryFile(suffix='.mp3', delete=False) as tmp:
            tmp.write(audio)
        limpiar(tmp.name, dst); os.unlink(tmp.name)
        clips[f['key']] = cid; dicho[cid] = texto; nuevos += 1; gastado += len(texto)
        print(f'[{i+1}/{len(frases)}] {texto}')
    silencio(os.path.join(OUT, '_p1.mp3'), 0.12)
    silencio(os.path.join(OUT, '_p2.mp3'), 0.35)
    silencio(os.path.join(OUT, '_p3.mp3'), 0.24)
    usados = set(clips.values()) | {'_p1', '_p2', '_p3'}
    for fn in os.listdir(OUT):
        if fn.endswith('.mp3') and fn[:-4] not in usados: os.remove(os.path.join(OUT, fn))
    json.dump({'voice': vname, 'voice_id': vid, 'model': MODELO, 'clips': clips, 'dicho': dicho},
              open(mpath, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
    print(f'\n✅ Voz «{vname}»: {len(clips)} de {len(frases)} frases listas ({nuevos} nuevas, unos {gastado} créditos).')

main()

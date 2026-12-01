# Corner Pro para Android

App de Android de Corner Pro (Capacitor), solo para uso personal, no para Google Play.

- La voz usa el motor de voz de Android y **baja tu música mientras habla** (plugin propio `EsquinaPlugin.java`).
- La pantalla se queda encendida durante el entreno y el botón atrás pausa la sesión.
- GitHub compila el APK solo en cada cambio: **Actions → Android → última ejecución → Artifacts → corner-pro-apk**.
- Está firmado siempre con la misma clave (`android/cornerpro-personal.keystore`), así cada APK nuevo se instala encima del anterior sin perder nada.
- `preparar_www.py` copia la web de la raíz del repositorio a `www/` antes de compilar.

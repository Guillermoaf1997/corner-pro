package com.guillermo.cornerpro;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelUuid;
import com.getcapacitor.PermissionState;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.getcapacitor.JSArray;
import java.util.UUID;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.WindowManager;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * La voz de la esquina: habla con el motor de voz de Android y, mientras habla,
 * pide a Android que baje un momento la música (Spotify, YouTube Music...) y luego la sube.
 * También mantiene la pantalla encendida durante el entreno.
 */
@CapacitorPlugin(
        name = "Esquina",
        permissions = {
                @Permission(strings = { Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT }, alias = "bt"),
                @Permission(strings = { Manifest.permission.ACCESS_FINE_LOCATION }, alias = "loc")
        })
public class EsquinaPlugin extends Plugin {
    private TextToSpeech tts;
    private boolean ready = false;
    private AudioManager audio;
    private AudioFocusRequest focusRequest;
    private final AtomicInteger pending = new AtomicInteger(0);
    private int seq = 0;

    private final AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    @Override
    public void load() {
        audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        tts = new TextToSpeech(getContext(), status -> {
            if (status == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(new Locale("es", "ES"));
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(new Locale("es"));
                }
                tts.setAudioAttributes(attrs);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { finished(); }
                    @Override public void onError(String id) { finished(); }
                    @Override public void onStop(String id, boolean interrupted) { finished(); }
                });
                ready = true;
            }
        });
    }

    private void finished() {
        if (pending.decrementAndGet() <= 0) {
            pending.set(0);
            voz.post(() -> { if (clipPlayers.isEmpty() && clipQueue.isEmpty() && pending.get() <= 0) releaseFocus(); });
        }
    }

    private void takeFocus() {
        if (audio == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(change -> {})
                        .build();
            }
            audio.requestAudioFocus(focusRequest);
        } else {
            audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        }
    }

    private void releaseFocus() {
        if (audio == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest != null) audio.abandonAudioFocusRequest(focusRequest);
        } else {
            audio.abandonAudioFocus(null);
        }
    }

    /* ---- Voz grabada: reproduce una frase hecha de trozos de audio (assets/public/voz/...), uno detrás de otro sin huecos ---- */
    /* Todo lo de los audios va en su propio hilo: preparar los trozos no frena la pantalla ni el reloj */
    private final ArrayDeque<List<String>> clipQueue = new ArrayDeque<>();
    private final List<MediaPlayer> clipPlayers = new ArrayList<>();
    private final Handler voz;
    {
        HandlerThread ht = new HandlerThread("corner-voz");
        ht.start();
        voz = new Handler(ht.getLooper());
    }

    private void stopClips() {
        for (MediaPlayer m : clipPlayers) {
            try { m.setOnCompletionListener(null); m.stop(); } catch (Exception ignored) {}
            try { m.release(); } catch (Exception ignored) {}
        }
        clipPlayers.clear();
    }

    private void playNextClip() {
        stopClips();
        List<String> files = clipQueue.poll();
        if (files == null) {
            if (pending.get() <= 0) releaseFocus();
            return;
        }
        List<MediaPlayer> ps = new ArrayList<>();
        for (String f : files) {
            try {
                AssetFileDescriptor fd = getContext().getAssets().openFd("public/" + f);
                MediaPlayer m = new MediaPlayer();
                m.setAudioAttributes(attrs);
                m.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                fd.close();
                m.prepare();
                ps.add(m);
            } catch (Exception ignored) {}
        }
        if (ps.isEmpty()) { playNextClip(); return; }
        for (int i = 0; i < ps.size() - 1; i++) ps.get(i).setNextMediaPlayer(ps.get(i + 1));
        ps.get(ps.size() - 1).setOnCompletionListener(m -> voz.post(this::playNextClip));
        clipPlayers.addAll(ps);
        takeFocus();
        ps.get(0).start();
    }

    @PluginMethod
    public void play(PluginCall call) {
        List<String> files = new ArrayList<>();
        try {
            JSArray arr = call.getArray("files");
            if (arr != null) for (int i = 0; i < arr.length(); i++) files.add(arr.getString(i));
        } catch (Exception ignored) {}
        boolean flush = Boolean.TRUE.equals(call.getBoolean("flush", false));
        voz.post(() -> {
            if (flush) { clipQueue.clear(); stopClips(); if (tts != null) tts.stop(); pending.set(0); }
            if (!files.isEmpty()) clipQueue.add(files);
            if (clipPlayers.isEmpty()) playNextClip();
        });
        call.resolve();
    }

    @PluginMethod
    public void speak(PluginCall call) {
        String text = call.getString("text", "");
        if (!ready || text == null || text.trim().isEmpty()) { call.resolve(); return; }
        float rate = call.getFloat("rate", 1.05f);
        boolean flush = Boolean.TRUE.equals(call.getBoolean("flush", false));
        tts.setSpeechRate(rate);
        if (flush) { tts.stop(); pending.set(0); voz.post(() -> { clipQueue.clear(); stopClips(); }); }
        takeFocus();
        pending.incrementAndGet();
        Bundle params = new Bundle();
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f);
        tts.speak(text, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, params, "cp" + (seq++));
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        if (tts != null) tts.stop();
        pending.set(0);
        voz.post(() -> { clipQueue.clear(); stopClips(); releaseFocus(); });
        call.resolve();
    }

    @PluginMethod
    public void keepAwake(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        getActivity().runOnUiThread(() -> {
            if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        JSObject r = new JSObject();
        r.put("on", on);
        call.resolve(r);
    }

    /* ====== Pulsómetro por Bluetooth (servicio estándar de frecuencia cardíaca 0x180D) ====== */
    private static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HR_MEAS = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private BluetoothGatt gatt;
    private boolean hrWanted = false;
    private String hrAddress = null;

    private String btAlias() { return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? "bt" : "loc"; }

    private void hrStatus(String state, String name) {
        JSObject o = new JSObject();
        o.put("state", state);
        if (name != null) o.put("name", name);
        notifyListeners("hrStatus", o);
    }

    @PluginMethod
    public void hrStart(PluginCall call) {
        hrAddress = call.getString("address", null);
        if (getPermissionState(btAlias()) != PermissionState.GRANTED) {
            requestPermissionForAlias(btAlias(), call, "hrPermCb");
            return;
        }
        hrWanted = true;
        scan();
        call.resolve();
    }

    @PermissionCallback
    private void hrPermCb(PluginCall call) {
        if (getPermissionState(btAlias()) == PermissionState.GRANTED) {
            hrWanted = true;
            scan();
            call.resolve();
        } else {
            hrStatus("sin_permiso", null);
            call.reject("Sin permiso de Bluetooth");
        }
    }

    private final Set<String> seen = new HashSet<>();

    @SuppressLint("MissingPermission")
    private void scan() {
        BluetoothManager bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) { hrStatus("bluetooth_apagado", null); return; }
        if (gatt != null) { try { gatt.close(); } catch (Exception e) {} gatt = null; }
        /* Aparato ya elegido: conecta directamente aunque no se anuncie */
        if (hrAddress != null && !hrAddress.isEmpty()) {
            try { connect(ad.getRemoteDevice(hrAddress)); return; } catch (Exception e) { hrAddress = null; }
        }
        scanner = ad.getBluetoothLeScanner();
        if (scanner == null) { hrStatus("bluetooth_apagado", null); return; }
        stopScan();
        seen.clear();
        hrStatus("buscando", null);
        /* Los que ya están conectados al móvil (por ejemplo una pulsera unida a su app) también se ofrecen */
        try {
            List<BluetoothDevice> con = bm.getConnectedDevices(BluetoothProfile.GATT);
            for (BluetoothDevice d : con) found(d, false, "conectado al móvil");
        } catch (Exception e) {}
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                boolean hr = false;
                if (r.getScanRecord() != null && r.getScanRecord().getServiceUuids() != null) {
                    for (ParcelUuid u : r.getScanRecord().getServiceUuids()) if (HR_SERVICE.equals(u.getUuid())) hr = true;
                }
                String n = d.getName();
                if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
                if (!hr && (n == null || n.isEmpty())) return;
                found(d, hr, n);
            }
            @Override public void onScanFailed(int code) { hrStatus("error", null); }
        };
        ScanSettings st = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        final ScanCallback mine = scanCb;
        scanner.startScan(null, st, scanCb);
        main.postDelayed(() -> { if (scanCb != null && scanCb == mine) { stopScan(); hrStatus("fin_busqueda", null); } }, 20000);
    }

    @SuppressLint("MissingPermission")
    private void found(BluetoothDevice d, boolean hr, String label) {
        if (!seen.add(d.getAddress())) return;
        JSObject o = new JSObject();
        String n = d.getName();
        o.put("address", d.getAddress());
        o.put("name", n != null ? n : (label != null ? label : d.getAddress()));
        o.put("hr", hr);
        o.put("note", label != null && label.equals("conectado al móvil") ? label : "");
        notifyListeners("hrFound", o);
    }

    @PluginMethod
    public void hrConnect(PluginCall call) {
        String a = call.getString("address", "");
        BluetoothManager bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || a == null || a.isEmpty()) { call.reject("Sin aparato"); return; }
        stopScan();
        hrWanted = true;
        hrAddress = a;
        try { connect(ad.getRemoteDevice(a)); call.resolve(); } catch (Exception e) { call.reject("Dirección no válida"); }
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        if (scanner != null && scanCb != null) { try { scanner.stopScan(scanCb); } catch (Exception e) {} }
        scanCb = null;
    }

    @SuppressLint("MissingPermission")
    private void connect(BluetoothDevice d) {
        hrStatus("conectando", d.getName());
        gatt = d.connectGatt(getContext(), false, new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (hrWanted) hrStatus("desconectado", d.getName());
                    try { g.close(); } catch (Exception e) {}
                    if (g == gatt) gatt = null;
                    if (hrWanted) { hrAddress = d.getAddress(); main.postDelayed(EsquinaPlugin.this::scan, 3000); }
                }
            }
            @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
                BluetoothGattService sv = g.getService(HR_SERVICE);
                BluetoothGattCharacteristic ch = sv == null ? null : sv.getCharacteristic(HR_MEAS);
                if (ch == null) {
                    /* Este aparato no envía pulso por el sistema estándar: se olvida y no se reintenta */
                    hrWanted = false; hrAddress = null;
                    hrStatus("sin_pulso", d.getName());
                    try { g.disconnect(); } catch (Exception e) {}
                    return;
                }
                g.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor ds = ch.getDescriptor(CCCD);
                if (ds != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(ds, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    } else {
                        ds.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        g.writeDescriptor(ds);
                    }
                }
                JSObject o = new JSObject();
                o.put("state", "conectado");
                o.put("name", d.getName());
                o.put("address", d.getAddress());
                notifyListeners("hrStatus", o);
            }
            @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) { beat(v); }
            @Override @SuppressWarnings("deprecation")
            public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                if (Build.VERSION.SDK_INT < 33) beat(c.getValue());
            }
        }, BluetoothDevice.TRANSPORT_LE);
    }

    private void beat(byte[] v) {
        if (v == null || v.length < 2) return;
        int flags = v[0] & 0xff;
        int bpm = (flags & 1) != 0 && v.length >= 3 ? ((v[1] & 0xff) | ((v[2] & 0xff) << 8)) : (v[1] & 0xff);
        if (bpm <= 0) return;
        JSObject o = new JSObject();
        o.put("bpm", bpm);
        notifyListeners("hr", o);
    }

    @SuppressLint("MissingPermission")
    @PluginMethod
    public void hrStop(PluginCall call) {
        hrWanted = false;
        stopScan();
        if (gatt != null) { try { gatt.disconnect(); gatt.close(); } catch (Exception e) {} gatt = null; }
        hrStatus("apagado", null);
        call.resolve();
    }

    @Override
    protected void handleOnDestroy() {
        if (tts != null) { tts.stop(); tts.shutdown(); }
        voz.post(() -> { clipQueue.clear(); stopClips(); voz.getLooper().quitSafely(); });
        releaseFocus();
        hrWanted = false;
        stopScan();
        if (gatt != null) { try { gatt.close(); } catch (Exception e) {} }
    }
}

package com.guillermo.cornerpro;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(EsquinaPlugin.class);
        super.onCreate(savedInstanceState);
    }
}

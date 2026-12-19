package com.example.voicetranslator;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends Activity {

    private Settings settings;
    private TranslationEngine engine;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private Spinner spinnerProvider;
    private EditText etAppId, etApiKey, etCustomUrl;
    private SeekBar seekRate, seekPitch;
    private TextView tvTestResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setTitle(R.string.settings_title);

        settings = new Settings(this);
        engine = new TranslationEngine(settings);

        spinnerProvider = findViewById(R.id.spinnerProvider);
        etAppId = findViewById(R.id.etAppId);
        etApiKey = findViewById(R.id.etApiKey);
        etCustomUrl = findViewById(R.id.etCustomUrl);
        seekRate = findViewById(R.id.seekRate);
        seekPitch = findViewById(R.id.seekPitch);
        tvTestResult = findViewById(R.id.tvTestResult);

        String[] entries = getResources().getStringArray(R.array.provider_entries);
        String[] values = getResources().getStringArray(R.array.provider_values);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, entries);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerProvider.setAdapter(adapter);

        loadSettings();

        findViewById(R.id.btnSave).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveSettings();
                Toast.makeText(SettingsActivity.this, "设置已保存", Toast.LENGTH_SHORT).show();
                finish();
            }
        });

        findViewById(R.id.btnReset).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                settings.reset();
                loadSettings();
                Toast.makeText(SettingsActivity.this, "已恢复默认设置", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnTest).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testTranslation();
            }
        });
    }

    private void loadSettings() {
        String provider = settings.getProvider();
        String[] values = getResources().getStringArray(R.array.provider_values);
        int index = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(provider)) { index = i; break; }
        }
        spinnerProvider.setSelection(index);
        etAppId.setText(settings.getAppId());
        etApiKey.setText(settings.getApiKey());
        etCustomUrl.setText(settings.getCustomUrl());
        seekRate.setProgress(settings.getTtsRateProgress());
        seekPitch.setProgress(settings.getTtsPitchProgress());
        tvTestResult.setText("");
    }

    private void saveSettings() {
        String[] values = getResources().getStringArray(R.array.provider_values);
        int pos = spinnerProvider.getSelectedItemPosition();
        if (pos < 0 || pos >= values.length) pos = 0;
        settings.setProvider(values[pos]);
        settings.setAppId(etAppId.getText().toString().trim());
        settings.setApiKey(etApiKey.getText().toString().trim());
        settings.setCustomUrl(etCustomUrl.getText().toString().trim());
        settings.setTtsRate(seekRate.getProgress());
        settings.setTtsPitch(seekPitch.getProgress());
    }

    private void testTranslation() {
        saveSettings();
        tvTestResult.setText("正在测试…");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final TranslationEngine.Result result = engine.translateSync("Hello", Constants.LANG_EN, Constants.LANG_ZH);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (result.ok) {
                            tvTestResult.setText("✓ 成功 [" + result.engine + "]\nHello → " + result.text);
                        } else {
                            tvTestResult.setText("✗ 失败：" + result.error
                                    + "\n提示：可换用其他服务或填写自己的密钥");
                        }
                    }
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}

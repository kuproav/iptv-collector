package com.iptvcollector.ui;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import com.iptvcollector.R;
import com.iptvcollector.core.Stats;
import com.iptvcollector.util.Categories;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Plain-text channel statistics. */
public class StatsActivity extends Activity {

    private TextView text;
    private final ExecutorService background = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_stats);
        text = (TextView) findViewById(R.id.tv_stats);
        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_back).post(new Runnable() {
            @Override
            public void run() {
                findViewById(R.id.btn_back).requestFocus();
            }
        });
        load();
    }

    private void load() {
        background.execute(new Runnable() {
            @Override
            public void run() {
                final String report;
                try {
                    report = buildReport(Stats.load(StatsActivity.this));
                } catch (Throwable t) {
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        text.setText(report);
                    }
                });
            }
        });
    }

    private String buildReport(Stats s) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("Каталог:              ").append(s.curatedAvailable).append(" доступно из ")
                .append(s.curatedTotal).append(" (в базе ")
                .append(s.curatedKnown).append(")\n");
        sb.append("Плейлист:             ").append(s.playlistCount).append(" каналов, ")
                .append(Ui.time(s.lastPlaylistTime)).append('\n');
        sb.append("Обновление списка:    ").append(Ui.time(s.lastSourceUpdate)).append('\n');
        sb.append("Проверка каналов:     ").append(Ui.time(s.lastValidation)).append('\n');
        sb.append("Телепрограмма:        ").append(s.epgExists
                ? s.epgProgrammes + " передач, " + Ui.time(s.epgTime) : "нет");
        sb.append("\n\nПо категориям каталога (доступно / всего):\n");
        for (Categories.Def def : Categories.all()) {
            int[] v = s.byCategoryCurated.get(def.key);
            int total = v == null ? 0 : v[0];
            int ok = v == null ? 0 : v[1];
            if (total == 0) {
                continue;
            }
            sb.append("  ").append(pad(def.title, 34)).append(ok).append(" / ").append(total)
                    .append('\n');
        }
        sb.append("\nВся база (диагностика):\n");
        sb.append("  Всего каналов:      ").append(s.total).append('\n');
        sb.append("  Доступно сейчас:    ").append(s.available).append('\n');
        sb.append("  Недоступно:         ").append(s.unavailable).append('\n');
        sb.append("  Ещё не проверено:   ").append(s.unknown).append('\n');
        sb.append("  Ссылок на потоки:   ").append(s.streams).append(" (рабочих ")
                .append(s.streamsOk).append(")\n");
        sb.append("  Источники:          ").append(s.sourcesEnabled).append(" из ")
                .append(s.sourcesTotal).append(" включено\n");
        boolean any = false;
        for (Map.Entry<String, int[]> e : s.byCategoryCurated.entrySet()) {
            if (!Categories.isKnown(e.getKey())) {
                any = true;
            }
        }
        if (any) {
            sb.append("  Другие (не распознаны)\n");
        }
        sb.append('\n');
        sb.append("Плейлист: http://127.0.0.1:").append(
                com.iptvcollector.core.Config.port(this)).append("/playlist.m3u\n");
        return sb.toString();
    }

    private static String pad(String s, int width) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < width) {
            sb.append(' ');
        }
        return sb.toString();
    }

    @Override
    protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }
}

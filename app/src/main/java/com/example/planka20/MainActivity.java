package com.example.planka20;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int DEFAULT_INTERVAL_SECONDS = 30;
    private static final int INTERVAL_COUNT = 10;
    private static final int PREPARATION_SECONDS = 5;
    private static final int LOCATION_PERMISSION_REQUEST_CODE = 42;
    private static final int LOCATION_TIMEOUT_MILLIS = 15_000;
    private static final String STATE_INTERVAL_TEXT = "interval_text";
    private static final String STATE_REMAINING_MILLIS = "remaining_millis";
    private static final String STATE_WAS_RUNNING = "was_running";
    private static final String STATE_WAS_PREPARING = "was_preparing";
    private static final String STATE_PREPARATION_SECONDS = "preparation_seconds";
    private static final String PREFS_NAME = "planka_settings";
    private static final String PREF_INTERVAL_SECONDS = "interval_seconds";

    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private boolean weatherLoading;
    private final java.util.ArrayList<WeatherForecast> forecasts = new java.util.ArrayList<>();
    private int forecastIndex;

    private void rotateForecast() {
        if (forecasts.isEmpty()) return;
        forecastIndex = (forecastIndex + 1) % forecasts.size();
        showWeatherForecast(forecasts.get(forecastIndex));
    }
    private long lastWeatherSuccess;
    @Override protected void onResume() {
        super.onResume();
        if (!weatherLoading && (lastWeatherSuccess == 0L
                || SystemClock.elapsedRealtime() - lastWeatherSuccess > 60_000L)) {
            loadWeatherForecast();
        }
    }

    private EditText intervalInput;
    private WeatherAnimationView weatherAnimationView;
    private TextView weatherSummaryView;
    private TextView weatherDetailsView;
    private TextView astronomyView;
    private double moonCycle;
    private long sunriseEpoch, sunsetEpoch;
    private TextView timerView;
    private TimerRing timerRing;
    private TextView totalView;
    private TextView exerciseIntervalView;
    private ImageView exerciseImageView;
    private TextView exerciseNameView;
    private TextView exerciseTimeView;
    private Button startButton;
    private Button stopButton;
    private int displayedExercise;
    private boolean darkMode;
    private ToneGenerator toneGenerator;

    private long remainingMillis;
    private long targetEndRealtime;
    private long preparationEndRealtime;
    private int preparationRemainingSeconds;
    private int lastBeepInterval;
    private boolean isRunning;
    private boolean isPreparing;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            remainingMillis = Math.max(0L, targetEndRealtime - SystemClock.elapsedRealtime());
            playBeepIfIntervalFinished();
            updateTimerText();

            if (remainingMillis == 0L) {
                isRunning = false;
                updateControls();
                updateKeepScreenOn();
                return;
            }

            timerHandler.postDelayed(this, 200L);
        }
    };

    private final Runnable preparationRunnable = new Runnable() {
        @Override
        public void run() {
            long millisUntilStart = Math.max(0L, preparationEndRealtime - SystemClock.elapsedRealtime());
            preparationRemainingSeconds = (int) ((millisUntilStart + 999L) / 1000L);

            if (preparationRemainingSeconds <= 0) {
                isPreparing = false;
                startTimerNow();
                return;
            }

            showPreparationCountdown();
            timerHandler.postDelayed(this, 100L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        darkMode = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean("dark_mode", false);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().getDecorView().setForceDarkAllowed(false);
        toneGenerator = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
        setContentView(createContentView());

        if (savedInstanceState == null) {
            resetTimerFromInput();
        } else {
            intervalInput.setText(savedInstanceState.getString(
                    STATE_INTERVAL_TEXT,
                    String.valueOf(DEFAULT_INTERVAL_SECONDS)
            ));
            remainingMillis = savedInstanceState.getLong(STATE_REMAINING_MILLIS, getTotalMillisFromInput());
            updateTimerText();

            if (savedInstanceState.getBoolean(STATE_WAS_PREPARING, false)) {
                startPreparationCountdown(savedInstanceState.getInt(
                        STATE_PREPARATION_SECONDS,
                        PREPARATION_SECONDS
                ));
            } else if (savedInstanceState.getBoolean(STATE_WAS_RUNNING, false)) {
                startTimerNow();
            } else {
                updateControls();
            }
        }

    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_INTERVAL_TEXT, intervalInput.getText().toString());
        outState.putLong(STATE_REMAINING_MILLIS, getCurrentRemainingMillis());
        outState.putBoolean(STATE_WAS_RUNNING, isRunning);
        outState.putBoolean(STATE_WAS_PREPARING, isPreparing);
        outState.putInt(STATE_PREPARATION_SECONDS, Math.max(1, preparationRemainingSeconds));
    }

    @Override
    protected void onDestroy() {
        timerHandler.removeCallbacks(tickRunnable);
        timerHandler.removeCallbacks(preparationRunnable);
        clearKeepScreenOn();
        if (toneGenerator != null) {
            toneGenerator.release();
            toneGenerator = null;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != LOCATION_PERMISSION_REQUEST_CODE) {
            return;
        }

        if (hasLocationPermission()) {
            fetchWeatherForDeviceLocation();
        } else {
            showWeatherMessage(R.string.weather_permission_required, "");
        }
    }

    private ScrollView createContentView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(Color.rgb(247, 248, 250));

        LinearLayout root = new LinearLayout(this);
        root.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        root.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(10), dp(16), dp(10));
        scrollView.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = insets.getSystemWindowInsetLeft();
            int top = insets.getSystemWindowInsetTop();
            int right = insets.getSystemWindowInsetRight();
            int bottom = insets.getSystemWindowInsetBottom();
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                left = safe.left; top = safe.top; right = safe.right; bottom = safe.bottom;
            } else if (android.os.Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                android.view.DisplayCutout cutout = insets.getDisplayCutout();
                left = Math.max(left, cutout.getSafeInsetLeft());
                top = Math.max(top, cutout.getSafeInsetTop());
                right = Math.max(right, cutout.getSafeInsetRight());
                bottom = Math.max(bottom, cutout.getSafeInsetBottom());
            }
            view.setPadding(left, top, right, bottom);
            return insets;
        });
        scrollView.post(scrollView::requestApplyInsets);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextColor(Color.rgb(0, 130, 95));
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        Button themeButton = new Button(this);
        themeButton.setText(darkMode ? "☀" : "☾");
        themeButton.setContentDescription("Сменить тему");
        themeButton.setTooltipText("Светлая / тёмная тема");
        themeButton.setBackgroundColor(Color.TRANSPARENT);
        themeButton.setTextColor(darkMode ? Color.WHITE : Color.rgb(35, 50, 45));
        themeButton.setOnClickListener(v -> {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("dark_mode", !darkMode).apply();
            recreate();
        });
        root.removeView(title);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(title, new LinearLayout.LayoutParams(0, dp(40), 1f));
        heading.addView(themeButton, new LinearLayout.LayoutParams(dp(48), dp(40)));
        root.addView(heading, new LinearLayout.LayoutParams(-1, dp(40)));

        TextView weatherTitle = new TextView(this);
        weatherTitle.setText(R.string.weather_title);
        weatherTitle.setVisibility(View.GONE);
        weatherTitle.setTextColor(Color.rgb(24, 31, 42));
        weatherTitle.setTextSize(15);
        weatherTitle.setTypeface(Typeface.DEFAULT_BOLD);
        weatherTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams weatherTitleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        weatherTitleParams.topMargin = dp(2);
        root.addView(weatherTitle, weatherTitleParams);

        weatherAnimationView = new WeatherAnimationView(this);
        LinearLayout.LayoutParams weatherAnimationParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(32)
        );
        weatherAnimationParams.topMargin = dp(2);
        root.addView(weatherAnimationView, weatherAnimationParams);

        weatherSummaryView = new TextView(this);
        weatherSummaryView.setText(R.string.weather_waiting);
        weatherSummaryView.setTextColor(Color.rgb(46, 57, 72));
        weatherSummaryView.setTextSize(13);
        weatherSummaryView.setGravity(Gravity.CENTER);
        weatherSummaryView.setMaxLines(2);
        LinearLayout.LayoutParams weatherSummaryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        weatherSummaryParams.topMargin = dp(3);
        root.addView(weatherSummaryView, weatherSummaryParams);

        weatherDetailsView = new TextView(this);
        weatherDetailsView.setTextColor(Color.rgb(90, 99, 112));
        weatherDetailsView.setTextSize(12);
        weatherDetailsView.setGravity(Gravity.CENTER);
        weatherDetailsView.setMaxLines(2);
        LinearLayout.LayoutParams weatherDetailsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        weatherDetailsParams.topMargin = dp(1);
        root.addView(weatherDetailsView, weatherDetailsParams);
        astronomyView = new TextView(this);
        astronomyView.setTextSize(11);
        astronomyView.setTextColor(Color.rgb(90, 99, 112));
        astronomyView.setGravity(Gravity.CENTER);
        astronomyView.setMaxLines(4);
        root.addView(astronomyView, new LinearLayout.LayoutParams(-1, -2));
        root.addView(new SkyView(this), new LinearLayout.LayoutParams(-1, dp(34)));

        timerView = new TextView(this);
        timerView.setTextColor(Color.rgb(15, 23, 42));
        timerView.setTextSize(32);
        timerView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timerView.setGravity(Gravity.CENTER);
        android.widget.FrameLayout timerFrame = new android.widget.FrameLayout(this);
        timerRing = new TimerRing(this);
        timerFrame.addView(timerRing, new android.widget.FrameLayout.LayoutParams(-1, -1));
        timerFrame.addView(timerView, new android.widget.FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(dp(144), dp(144));
        timerParams.topMargin = dp(4);
        root.addView(timerFrame, timerParams);

        totalView = new TextView(this);
        totalView.setTextColor(Color.rgb(90, 99, 112));
        totalView.setTextSize(13);
        totalView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams totalParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        totalParams.topMargin = dp(1);
        root.addView(totalView, totalParams);

        TextView intervalLabel = new TextView(this);
        intervalLabel.setText(R.string.interval_label);
        intervalLabel.setTextColor(Color.rgb(46, 57, 72));
        intervalLabel.setTextSize(12);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        labelParams.topMargin = dp(8);
        root.addView(intervalLabel, labelParams);

        intervalInput = new EditText(this);
        intervalInput.setText(String.valueOf(getSavedIntervalSeconds()));
        intervalInput.setSelectAllOnFocus(true);
        intervalInput.setSingleLine(true);
        intervalInput.setGravity(Gravity.CENTER);
        intervalInput.setTextSize(20);
        intervalInput.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(0, 150, 110)));
        intervalInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        intervalInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        intervalInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                if (!isRunning && !isPreparing) {
                    saveIntervalSecondsFromInput();
                    resetTimerFromInput();
                }
            }
        });
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(42)
        );
        inputParams.topMargin = dp(2);
        root.addView(intervalInput, inputParams);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        buttonsParams.topMargin = dp(8);
        root.addView(buttons, buttonsParams);

        startButton = createButton(R.string.button_start);
        startButton.setOnClickListener(view -> { if (isRunning || isPreparing) stopTimer(); else startTimer(); });
        LinearLayout.LayoutParams primaryParams = createButtonParams(0);
        primaryParams.weight = 3f;
        buttons.addView(startButton, primaryParams);

        stopButton = createButton(R.string.button_stop);
        stopButton.setOnClickListener(view -> stopTimer());
        buttons.addView(stopButton, createButtonParams(dp(10)));
        stopButton.setVisibility(View.GONE);

        Button resetButton = createButton(R.string.button_reset);
        resetButton.setText("↻");
        resetButton.setTextSize(25);
        resetButton.setPadding(0, 0, 0, 0);
        resetButton.setIncludeFontPadding(false);
        resetButton.setGravity(Gravity.CENTER);
        resetButton.setContentDescription("Сброс");
        resetButton.setTooltipText("Сброс");
        resetButton.setOnClickListener(view -> resetTimerFromInput());
        buttons.addView(resetButton, createButtonParams(dp(10)));

        exerciseIntervalView = new TextView(this);
        exerciseIntervalView.setTextColor(Color.rgb(90, 99, 112));
        exerciseIntervalView.setTextSize(12);
        exerciseIntervalView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams exerciseIntervalParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        exerciseIntervalParams.topMargin = dp(8);
        root.addView(exerciseIntervalView, exerciseIntervalParams);

        exerciseImageView = new ImageView(this);
        exerciseImageView.setAdjustViewBounds(true);
        exerciseImageView.setBackgroundColor(Color.WHITE);
        exerciseImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(100)
        );
        imageParams.topMargin = dp(4);
        root.addView(exerciseImageView, imageParams);

        exerciseNameView = new TextView(this);
        exerciseNameView.setTextColor(Color.rgb(24, 31, 42));
        exerciseNameView.setTextSize(17);
        exerciseNameView.setTypeface(Typeface.DEFAULT_BOLD);
        exerciseNameView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams exerciseNameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        exerciseNameParams.topMargin = dp(6);
        root.addView(exerciseNameView, exerciseNameParams);

        exerciseTimeView = new TextView(this);
        exerciseTimeView.setTextColor(Color.rgb(90, 99, 112));
        exerciseTimeView.setTextSize(14);
        exerciseTimeView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams exerciseTimeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        exerciseTimeParams.topMargin = dp(2);
        root.addView(exerciseTimeView, exerciseTimeParams);

        TextView copyrightView = new TextView(this);
        copyrightView.setText(R.string.app_copyright);
        copyrightView.setTextColor(Color.rgb(125, 134, 148));
        copyrightView.setTextSize(11);
        copyrightView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams copyrightParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        copyrightParams.topMargin = dp(8);
        root.addView(copyrightView, copyrightParams);

        scrollView.addView(root);
        if (darkMode) {
            scrollView.setBackgroundColor(Color.rgb(24, 26, 29));
            applyDarkText(root);
            getWindow().setStatusBarColor(Color.rgb(24, 26, 29));
            getWindow().setNavigationBarColor(Color.rgb(24, 26, 29));
            getWindow().getDecorView().setSystemUiVisibility(0);
        }
        return scrollView;
    }

    private void applyDarkText(View view) {
        if (view instanceof TextView && !(view instanceof Button)) {
            ((TextView) view).setTextColor(Color.rgb(225, 232, 230));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) applyDarkText(group.getChildAt(i));
        }
    }

    private Button createButton(int textResId) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setPadding(0, 0, 0, 0);
        button.setIncludeFontPadding(false);
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setText(textResId);
        button.setAllCaps(false);
        button.setTextSize(14);
        int color = textResId == R.string.button_start ? Color.rgb(0, 145, 103)
                : textResId == R.string.button_stop ? Color.rgb(236, 100, 82) : Color.rgb(218, 226, 231);
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(8));
        button.setBackground(background);
        button.setTextColor(textResId == R.string.button_reset ? Color.rgb(30, 45, 50) : Color.WHITE);
        return button;
    }

    private class SkyView extends View {
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        SkyView(Context context) { super(context); }
        @Override protected void onDraw(Canvas canvas) {
            float y = getHeight() - dp(7), r = dp(4), x = getWidth() * .12f;
            double t = SystemClock.elapsedRealtime() / 1000.0;
            brush.setStrokeWidth(dp(1));
            float start = getWidth() * .12f, end = getWidth() * .66f, base = y;
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(start, base);
            path.quadTo((start + end) / 2, -dp(15), end, base);
            brush.setStyle(Paint.Style.STROKE);
            brush.setColor(Color.rgb(135, 155, 160));
            canvas.drawPath(path, brush);
            brush.setStyle(Paint.Style.FILL);
            long now = System.currentTimeMillis();
            double progress = sunsetEpoch > sunriseEpoch ? (double)(now - sunriseEpoch) / (sunsetEpoch - sunriseEpoch) : -1;
            boolean daytime = progress >= 0 && progress <= 1;
            double f = Math.max(0, Math.min(1, progress));
            x = start + (end - start) * (float)f;
            y = (float)((1-f)*(1-f)*base + 2*(1-f)*f*(-dp(15)) + f*f*base);
            if (daytime) {
            brush.setColor(Color.rgb(242, 171, 43));
            for (int i = 0; i < 12; i++) {
                double a = i * Math.PI / 6 + t * .12;
                canvas.drawLine(x + (float)Math.cos(a) * (r + dp(3)), y + (float)Math.sin(a) * (r + dp(3)),
                        x + (float)Math.cos(a) * (r + dp(6)), y + (float)Math.sin(a) * (r + dp(6)), brush);
            }
            canvas.drawCircle(x, y, r, brush);
            }
            y = getHeight() / 2f;
            x = getWidth() * .85f;
            brush.setColor(Color.rgb(61, 83, 105));
            canvas.drawCircle(x, y, r + dp(1), brush);
            brush.setColor(Color.rgb(215, 224, 235));
            canvas.save();
            canvas.clipRect(x-r, y-r, x-r + (float)(r * (1 - Math.cos(moonCycle * Math.PI * 2))), y+r);
            canvas.drawCircle(x, y, r, brush);
            canvas.restore();
            for (int i = 0; i < 5; i++) {
                brush.setColor(Color.argb((int)(120 + 90 * Math.sin(t * 1.5 + i)), 100, 125, 151));
                canvas.drawCircle(getWidth() * (.75f + i * .04f), dp(3) + (i%2)*dp(4), dp(1), brush);
            }
            if (isShown() && getWindowVisibility() == VISIBLE) postInvalidateDelayed(50);
        }
    }

    private class TimerRing extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        TimerRing(Context context) { super(context); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float inset = dp(8);
            RectF bounds = new RectF(inset, inset, getWidth() - inset, getHeight() - inset);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(6));
            paint.setStrokeCap(Paint.Cap.ROUND);
            int completed = intervalInput == null ? 0 : getCompletedIntervals(remainingMillis);
            for (int i = 0; i < INTERVAL_COUNT; i++) {
                paint.setColor(i < completed ? Color.rgb(0, 160, 112) : Color.rgb(216, 229, 225));
                canvas.drawArc(bounds, -90 + i * 36 + 3, 28, false, paint);
            }
            if (intervalInput != null && !isPreparing) {
                paint.setStrokeWidth(dp(3));
                paint.setColor(Color.rgb(239, 109, 87));
                bounds.inset(dp(9), dp(9));
                float fraction = getTotalMillisFromInput() == 0 ? 0 : (float) remainingMillis / getTotalMillisFromInput();
                canvas.drawArc(bounds, -90, 360 * fraction, false, paint);
            }
        }
    }

    private LinearLayout.LayoutParams createButtonParams(int leftMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0,
                dp(42),
                1f
        );
        params.leftMargin = leftMargin;
        return params;
    }

    private void loadWeatherForecast() {
        showWeatherMessage(R.string.weather_loading_location, "");

        if (!hasLocationPermission()) {
            requestPermissions(
                    new String[]{
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.ACCESS_FINE_LOCATION
                    },
                    LOCATION_PERMISSION_REQUEST_CODE
            );
            return;
        }

        fetchWeatherForDeviceLocation();
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void fetchWeatherForDeviceLocation() {
        LocationManager locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null) {
            showWeatherMessage(R.string.weather_location_unavailable, "");
            return;
        }

        try {
            Location lastKnownLocation = getBestLastKnownLocation(locationManager);
            if (lastKnownLocation != null) {
                fetchWeather(lastKnownLocation);
                return;
            }

            String provider = getBestEnabledProvider(locationManager);
            if (provider == null) {
                showWeatherMessage(R.string.weather_location_disabled, "");
                return;
            }

            showWeatherMessage(R.string.weather_waiting_location, "");
            final boolean[] resolved = {false};
            LocationListener listener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    if (resolved[0]) {
                        return;
                    }

                    resolved[0] = true;
                    locationManager.removeUpdates(this);
                    fetchWeather(location);
                }
            };

            locationManager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper());
            timerHandler.postDelayed(() -> {
                if (resolved[0]) {
                    return;
                }

                resolved[0] = true;
                locationManager.removeUpdates(listener);
                showWeatherMessage(R.string.weather_location_unavailable, "");
            }, LOCATION_TIMEOUT_MILLIS);
        } catch (SecurityException ignored) {
            showWeatherMessage(R.string.weather_permission_required, "");
        }
    }

    private Location getBestLastKnownLocation(LocationManager locationManager) throws SecurityException {
        Location bestLocation = null;
        List<String> providers = locationManager.getProviders(true);
        for (String provider : providers) {
            Location location = locationManager.getLastKnownLocation(provider);
            if (location == null) {
                continue;
            }

            if (bestLocation == null || location.getTime() > bestLocation.getTime()) {
                bestLocation = location;
            }
        }
        return bestLocation;
    }

    private String getBestEnabledProvider(LocationManager locationManager) {
        if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            return LocationManager.NETWORK_PROVIDER;
        }
        if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            return LocationManager.GPS_PROVIDER;
        }

        List<String> providers = locationManager.getProviders(true);
        if (providers.isEmpty()) {
            return null;
        }
        return providers.get(0);
    }

    private void fetchWeather(Location location) {
        if (weatherLoading) return;
        weatherLoading = true;
        loadAstronomy(location);
        showWeatherMessage(R.string.weather_loading_forecast, "");

        String[] sources = {"MET Norway", "7Timer", "Open-Meteo", "wttr.in"};
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger(sources.length);
        for (int index = 0; index < sources.length; index++) {
            final int provider = index;
            pool.execute(() -> {
                try {
                    WeatherForecast forecast;
                    if (provider == 0) forecast = downloadMet(location);
                    else if (provider == 1) forecast = downloadSevenTimer(location);
                    else if (provider == 2) forecast = downloadWeatherForecast(location);
                    else forecast = downloadWttr(location);
                    forecast.source = sources[provider];
                    forecast.locationName = formatCoordinates(location);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        forecasts.removeIf(item -> item.source.equals(forecast.source));
                        forecasts.add(forecast);
                        lastWeatherSuccess = SystemClock.elapsedRealtime();
                        showWeatherForecast(forecasts.get(Math.min(forecastIndex, forecasts.size() - 1)));
                    });
                    android.util.Log.i("PlankaWeather", "SUCCESS " + sources[provider]);
                    String city = resolveLocationName(location);
                    runOnUiThread(() -> {
                        forecast.locationName = city;
                        if (!isDestroyed() && !forecasts.isEmpty()) showWeatherForecast(forecasts.get(Math.min(forecastIndex, forecasts.size() - 1)));
                    });
                } catch (Exception error) {
                    android.util.Log.w("PlankaWeather", "FAILED " + sources[provider] + ": " + error);
                } finally {
                    if (pending.decrementAndGet() == 0) runOnUiThread(() -> {
                        weatherLoading = false;
                        if (!isDestroyed() && forecasts.isEmpty()) showWeatherMessage(R.string.weather_load_error, "");
                    });
                }
            });
        }
        pool.shutdown();
    }

    private void loadAstronomy(Location location) {
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
        double phase = org.shredzone.commons.suncalc.MoonIllumination.compute().on(now).execute().getPhase();
        double cycle = (phase + 180) / 360;
        moonCycle = cycle;
        String[] phases = {"новолуние", "растущий серп", "первая четверть", "растущая Луна",
                "полнолуние", "убывающая Луна", "последняя четверть", "убывающий серп"};
        String[] signs = {"Овен", "Телец", "Близнецы", "Рак", "Лев", "Дева", "Весы", "Скорпион", "Стрелец", "Козерог", "Водолей", "Рыбы"};
        // In suncalc 3.11 this method returns the unrotated ecliptic vector.
        double longitude = Math.toDegrees(org.shredzone.commons.suncalc.util.Moon.positionEquatorial(
                new org.shredzone.commons.suncalc.util.JulianDate(now)).getPhi());
        int sign = (int)(((longitude % 360 + 360) % 360) / 30);
        java.time.format.DateTimeFormatter dateFormat = java.time.format.DateTimeFormatter.ofPattern("dd.MM");
        String newMoon = org.shredzone.commons.suncalc.MoonPhase.compute().on(now).phase(0).execute().getTime().format(dateFormat);
        String fullMoon = org.shredzone.commons.suncalc.MoonPhase.compute().on(now).phase(180).execute().getTime().format(dateFormat);
        String moon = "Луна: " + phases[(int) Math.floor(cycle * 8 + 0.5) % 8] + " · " + signs[sign]
                + "\nНоволуние " + newMoon + " · Полнолуние " + fullMoon;
        astronomyView.setText(moon);
        new Thread(() -> {
            try {
                org.shredzone.commons.suncalc.SunTimes times = org.shredzone.commons.suncalc.SunTimes.compute()
                        .on(now.toLocalDate()).timezone(now.getZone()).at(location.getLatitude(), location.getLongitude()).execute();
                java.time.format.DateTimeFormatter format = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
                if (times.getRise() == null || times.getSet() == null) {
                    sunriseEpoch = sunsetEpoch = 0;
                    runOnUiThread(() -> { if (!isDestroyed()) astronomyView.setText("Нет восхода или заката сегодня\n" + moon); });
                    return;
                }
                sunriseEpoch = times.getRise().toInstant().toEpochMilli();
                sunsetEpoch = times.getSet().toInstant().toEpochMilli();
                String rise = times.getRise().format(format);
                String set = times.getSet().format(format);
                runOnUiThread(() -> { if (!isDestroyed()) astronomyView.setText("Восход " + rise + " · Закат " + set + "\n" + moon); });
                android.util.Log.i("PlankaWeather", "Astronomy loaded: " + rise + " / " + set);
            } catch (Exception error) {
                android.util.Log.w("PlankaWeather", "Astronomy unavailable: " + error);
                runOnUiThread(() -> { if (!isDestroyed()) astronomyView.setText("Восход и закат недоступны · " + moon); });
            }
        }).start();
    }

    private JSONObject readWeatherJson(String endpoint) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(12000);
        connection.setRequestProperty("User-Agent", "Planka/2.0 https://github.com/vladyanych297-beep/planka-2.0");
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }
            return new JSONObject(body.toString());
        } finally { connection.disconnect(); }
    }

    private WeatherForecast downloadMet(Location location) throws Exception {
        JSONObject root = readWeatherJson(String.format(Locale.US,
                "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=%.4f&lon=%.4f", location.getLatitude(), location.getLongitude()));
        JSONArray series = root.getJSONObject("properties").getJSONArray("timeseries");
        JSONObject first = series.getJSONObject(0).getJSONObject("data");
        double temperature = first.getJSONObject("instant").getJSONObject("details").getDouble("air_temperature");
        double min = temperature, max = temperature, rain = 0;
        String today = java.time.LocalDate.now().toString();
        for (int i = 0; i < series.length(); i++) {
            JSONObject item = series.getJSONObject(i);
            if (!java.time.OffsetDateTime.parse(item.getString("time")).atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDate().toString().equals(today)) continue;
            JSONObject data = item.getJSONObject("data");
            double t = data.getJSONObject("instant").getJSONObject("details").getDouble("air_temperature");
            min = Math.min(min, t); max = Math.max(max, t);
            JSONObject hour = data.optJSONObject("next_1_hours");
            if (hour != null) rain += hour.getJSONObject("details").optDouble("precipitation_amount", 0);
        }
        JSONObject next = first.optJSONObject("next_1_hours");
        if (next == null) next = first.optJSONObject("next_6_hours");
        String symbol = next == null ? "" : next.getJSONObject("summary").getString("symbol_code");
        int code = symbol.contains("thunder") ? 95 : symbol.contains("snow") ? 71 : symbol.contains("rain") ? 61
                : symbol.contains("fog") ? 45 : symbol.contains("partly") ? 2 : symbol.contains("cloud") ? 3 : 0;
        return new WeatherForecast(code, getWeatherDescription(code), temperature, min, max, -1, rain);
    }

    private WeatherForecast downloadSevenTimer(Location location) throws Exception {
        JSONObject root = readWeatherJson(String.format(Locale.US,
                "https://www.7timer.info/bin/api.pl?lon=%.4f&lat=%.4f&product=civillight&output=json", location.getLongitude(), location.getLatitude()));
        JSONArray days = root.getJSONArray("dataseries");
        int date = Integer.parseInt(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE));
        for (int i = 0; i < days.length(); i++) {
            JSONObject day = days.getJSONObject(i);
            if (day.getInt("date") != date) continue;
            String symbol = day.getString("weather");
            int code = symbol.contains("rain") ? 61 : symbol.contains("snow") ? 71 : symbol.contains("cloud") ? 3 : 0;
            JSONObject t = day.getJSONObject("temp2m");
            return new WeatherForecast(code, getWeatherDescription(code), Double.NaN, t.getDouble("min"), t.getDouble("max"), -1, Double.NaN);
        }
        throw new IOException("No forecast for today");
    }

    private WeatherForecast downloadWttr(Location location) throws Exception {
        URL url = new URL(String.format(Locale.US, "https://wttr.in/%.5f,%.5f?format=j1",
                location.getLatitude(), location.getLongitude()));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(45_000);
        connection.setRequestProperty("User-Agent", "Planka/2.0");
        try {
            if (connection.getResponseCode() != 200) throw new IOException("wttr.in HTTP " + connection.getResponseCode());
            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }
            JSONObject root = new JSONObject(body.toString());
            JSONObject current = root.getJSONArray("current_condition").getJSONObject(0);
            JSONObject day = root.getJSONArray("weather").getJSONObject(0);
            int probability = 0;
            double precipitation = 0;
            JSONArray hourly = day.getJSONArray("hourly");
            for (int i = 0; i < hourly.length(); i++) {
                probability = Math.max(probability, hourly.getJSONObject(i).optInt("chanceofrain", 0));
                precipitation += hourly.getJSONObject(i).optDouble("precipMM", 0);
            }
            int code = current.getInt("weatherCode");
            int wmo = code == 113 ? 0 : code == 116 ? 2 : code == 119 || code == 122 ? 3
                    : code == 143 || code == 248 || code == 260 ? 45
                    : code == 200 || code >= 386 ? 95 : code >= 179 && code <= 230 ? 71 : 61;
            return new WeatherForecast(wmo, getWeatherDescription(wmo), current.getDouble("temp_C"),
                    day.getDouble("mintempC"), day.getDouble("maxtempC"), probability, precipitation);
        } finally { connection.disconnect(); }
    }

    @SuppressWarnings("deprecation")
    private String resolveLocationName(Location location) {
        Geocoder geocoder = new Geocoder(this, Locale.getDefault());
        try {
            List<Address> addresses = geocoder.getFromLocation(
                    location.getLatitude(),
                    location.getLongitude(),
                    1
            );
            if (addresses == null || addresses.isEmpty()) {
                return formatCoordinates(location);
            }

            Address address = addresses.get(0);
            String locality = firstNotEmpty(
                    address.getLocality(),
                    address.getSubAdminArea(),
                    address.getAdminArea()
            );
            String country = address.getCountryName();

            if (!locality.isEmpty() && country != null && !country.trim().isEmpty()) {
                return getString(R.string.weather_location_city_country, locality, country.trim());
            }
            if (!locality.isEmpty()) {
                return locality;
            }
            if (country != null && !country.trim().isEmpty()) {
                return country.trim();
            }
        } catch (IOException | IllegalArgumentException ignored) {
        }

        return formatCoordinates(location);
    }

    private String firstNotEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private String formatCoordinates(Location location) {
        return String.format(
                Locale.getDefault(),
                "%.3f, %.3f",
                location.getLatitude(),
                location.getLongitude()
        );
    }

    private WeatherForecast downloadWeatherForecast(Location location) throws Exception {
        String urlString = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f"
                        + "&current=temperature_2m,weather_code"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum"
                        + "&timezone=auto&forecast_days=1",
                location.getLatitude(),
                location.getLongitude()
        );

        HttpURLConnection connection = (HttpURLConnection) new URL(urlString).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        connection.setRequestMethod("GET");

        try {
            int statusCode = connection.getResponseCode();
            if (statusCode < 200 || statusCode >= 300) {
                throw new IllegalStateException("Weather request failed: " + statusCode);
            }

            StringBuilder response = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(),
                    StandardCharsets.UTF_8
            ))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
            }

            JSONObject root = new JSONObject(response.toString());
            JSONObject current = root.optJSONObject("current");
            JSONObject daily = root.getJSONObject("daily");

            int weatherCode = getOptionalInt(daily.getJSONArray("weather_code"), 0, -1);
            double currentTemperature = current == null
                    ? Double.NaN
                    : current.optDouble("temperature_2m", Double.NaN);

            return new WeatherForecast(
                    weatherCode,
                    getWeatherDescription(weatherCode),
                    currentTemperature,
                    getOptionalDouble(daily.getJSONArray("temperature_2m_min"), 0, Double.NaN),
                    getOptionalDouble(daily.getJSONArray("temperature_2m_max"), 0, Double.NaN),
                    getOptionalInt(daily.optJSONArray("precipitation_probability_max"), 0, -1),
                    getOptionalDouble(daily.optJSONArray("precipitation_sum"), 0, Double.NaN)
            );
        } finally {
            connection.disconnect();
        }
    }

    private double getOptionalDouble(JSONArray values, int index, double fallback) {
        if (values == null || index >= values.length() || values.isNull(index)) {
            return fallback;
        }
        return values.optDouble(index, fallback);
    }

    private int getOptionalInt(JSONArray values, int index, int fallback) {
        if (values == null || index >= values.length() || values.isNull(index)) {
            return fallback;
        }
        return values.optInt(index, fallback);
    }

    private void showWeatherForecast(WeatherForecast forecast) {
        weatherAnimationView.setWeatherCode(forecast.weatherCode);
        if (Double.isNaN(forecast.currentTemperature)) {
            weatherSummaryView.setText(getString(
                    R.string.weather_summary_no_current,
                    forecast.description,
                    formatTemperature(forecast.minTemperature),
                    formatTemperature(forecast.maxTemperature)
            ));
        } else {
            weatherSummaryView.setText(getString(
                    R.string.weather_summary,
                    forecast.description,
                    formatTemperature(forecast.currentTemperature),
                    formatTemperature(forecast.minTemperature),
                    formatTemperature(forecast.maxTemperature)
            ));
        }

        weatherDetailsView.setText(forecast.locationName);
        android.util.Log.i("PlankaWeather", "Displayed " + forecast.source);
    }

    private void showWeatherMessage(int summaryResId, String details) {
        weatherAnimationView.setWeatherCode(-1);
        weatherSummaryView.setText(summaryResId);
        weatherDetailsView.setText(details);
    }

    private String getWeatherDescription(int weatherCode) {
        switch (weatherCode) {
            case 0:
                return "ясно";
            case 1:
            case 2:
            case 3:
                return "переменная облачность";
            case 45:
            case 48:
                return "туман";
            case 51:
            case 53:
            case 55:
                return "морось";
            case 56:
            case 57:
                return "ледяная морось";
            case 61:
            case 63:
            case 65:
                return "дождь";
            case 66:
            case 67:
                return "ледяной дождь";
            case 71:
            case 73:
            case 75:
                return "снег";
            case 77:
                return "снежные зерна";
            case 80:
            case 81:
            case 82:
                return "ливни";
            case 85:
            case 86:
                return "снежные ливни";
            case 95:
                return "гроза";
            case 96:
            case 99:
                return "гроза с градом";
            default:
                return "прогноз доступен";
        }
    }

    private String formatTemperature(double value) {
        if (Double.isNaN(value)) {
            return getString(R.string.weather_value_unknown);
        }
        return String.format(Locale.getDefault(), "%.0f°C", value);
    }

    private String formatPrecipitationProbability(int value) {
        if (value < 0) {
            return getString(R.string.weather_value_unknown);
        }
        return String.format(Locale.getDefault(), "%d%%", value);
    }

    private String formatPrecipitationSum(double value) {
        if (Double.isNaN(value)) {
            return getString(R.string.weather_value_unknown);
        }
        return String.format(Locale.getDefault(), "%.1f мм", value);
    }

    private void startTimer() {
        if (isRunning || isPreparing) {
            return;
        }

        normalizeEmptyIntervalInput();
        if (!weatherLoading && (lastWeatherSuccess == 0L
                || SystemClock.elapsedRealtime() - lastWeatherSuccess > 60_000L)) {
            loadWeatherForecast();
        }
        AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) {
            int minimum = Math.max(1, (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) + 1) / 2);
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < minimum) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, minimum, AudioManager.FLAG_SHOW_UI);
            }
            toneGenerator.startTone(ToneGenerator.TONE_PROP_BEEP, 300);
        }
        if (remainingMillis <= 0L) {
            remainingMillis = getTotalMillisFromInput();
        }

        startPreparationCountdown(PREPARATION_SECONDS);
    }

    private void startPreparationCountdown(int seconds) {
        isPreparing = true;
        preparationRemainingSeconds = Math.max(1, seconds);
        preparationEndRealtime = SystemClock.elapsedRealtime() + preparationRemainingSeconds * 1_000L;
        timerHandler.removeCallbacks(tickRunnable);
        timerHandler.removeCallbacks(preparationRunnable);
        timerHandler.post(preparationRunnable);
        updateControls();
        updateKeepScreenOn();
    }

    private void showPreparationCountdown() {
        timerView.animate().scaleX(1.08f).scaleY(1.08f).setDuration(250).withEndAction(() ->
                timerView.animate().scaleX(1f).scaleY(1f).setDuration(250).start()).start();
        if (timerRing != null) timerRing.invalidate();
        timerView.setText(String.format(Locale.getDefault(), "%d", preparationRemainingSeconds));
        totalView.setText(getString(R.string.preparation_status));
        updateExerciseView();
    }

    private void startTimerNow() {
        if (remainingMillis <= 0L) {
            remainingMillis = getTotalMillisFromInput();
        }

        lastBeepInterval = getCompletedIntervals(remainingMillis);
        isPreparing = false;
        isRunning = true;
        targetEndRealtime = SystemClock.elapsedRealtime() + remainingMillis;
        timerHandler.removeCallbacks(preparationRunnable);
        timerHandler.removeCallbacks(tickRunnable);
        timerHandler.post(tickRunnable);
        updateControls();
        updateKeepScreenOn();
    }

    private void stopTimer() {
        if (isPreparing) {
            isPreparing = false;
            timerHandler.removeCallbacks(preparationRunnable);
            updateTimerText();
            updateControls();
            updateKeepScreenOn();
            return;
        }

        if (!isRunning) {
            return;
        }

        remainingMillis = getCurrentRemainingMillis();
        isRunning = false;
        timerHandler.removeCallbacks(tickRunnable);
        updateTimerText();
        updateControls();
        updateKeepScreenOn();
    }

    private void resetTimerFromInput() {
        isPreparing = false;
        isRunning = false;
        timerHandler.removeCallbacks(preparationRunnable);
        timerHandler.removeCallbacks(tickRunnable);
        remainingMillis = getTotalMillisFromInput();
        lastBeepInterval = 0;
        updateTimerText();
        updateControls();
        updateKeepScreenOn();
    }

    private void playBeepIfIntervalFinished() {
        int completedIntervals = getCompletedIntervals(remainingMillis);
        if (completedIntervals <= lastBeepInterval) {
            return;
        }

        lastBeepInterval = completedIntervals;
        android.util.Log.i("PlankaTimer", "Interval completed: " + completedIntervals);
        rotateForecast();
        if (toneGenerator != null) {
            android.util.Log.i("PlankaTimer", "Beep accepted: " + toneGenerator.startTone(ToneGenerator.TONE_PROP_BEEP, 150));
        }
    }

    private int getCompletedIntervals(long currentRemainingMillis) {
        long intervalMillis = getIntervalMillis();
        if (intervalMillis <= 0L) {
            return 0;
        }

        long elapsedMillis = Math.max(0L, getTotalMillisFromInput() - Math.max(0L, currentRemainingMillis));
        return (int) Math.min(INTERVAL_COUNT, elapsedMillis / intervalMillis);
    }

    private void updateTimerText() {
        if (timerRing != null) timerRing.invalidate();
        timerView.setText(formatDuration(remainingMillis));
        totalView.setText("10 интервалов · " + formatDuration(getTotalMillisFromInput()));
        if (remainingMillis == 0L) {
            timerView.setText("✓");
            totalView.setText("Тренировка завершена");
            timerView.animate().rotationBy(360).setDuration(500).start();
        }
        updateExerciseView();
    }

    private void updateExerciseView() {
        int intervalNumber = getActiveIntervalNumber();
        int nameResId = getExerciseNameResId(intervalNumber);
        if (displayedExercise != intervalNumber) {
            displayedExercise = intervalNumber;
            exerciseImageView.setAlpha(.2f);
            exerciseImageView.animate().alpha(1f).setDuration(350).start();
        }

        exerciseIntervalView.setText(getString(
                R.string.exercise_interval,
                intervalNumber,
                INTERVAL_COUNT
        ));
        exerciseImageView.setImageResource(getExerciseImageResId(intervalNumber));
        exerciseImageView.setContentDescription(getString(nameResId));
        exerciseNameView.setText(nameResId);
        exerciseTimeView.setText(getExerciseTimeText(intervalNumber));
        if (intervalNumber == 4 || intervalNumber == 5) exerciseTimeView.append(intervalNumber == 4 ? " · Левая нога" : " · Правая нога");
        if (intervalNumber == 6 || intervalNumber == 7) exerciseTimeView.append(intervalNumber == 6 ? " · Левая сторона" : " · Правая сторона");
    }

    private int getActiveIntervalNumber() {
        long intervalMillis = getIntervalMillis();
        if (intervalMillis <= 0L) {
            return 1;
        }

        long elapsedMillis = Math.max(0L, getTotalMillisFromInput() - Math.max(0L, remainingMillis));
        int intervalNumber = (int) (elapsedMillis / intervalMillis) + 1;
        return Math.max(1, Math.min(INTERVAL_COUNT, intervalNumber));
    }

    private int getExerciseImageResId(int intervalNumber) {
        switch (intervalNumber) {
            case 3:
                return R.drawable.planka_panel_02;
            case 4:
            case 5:
                return R.drawable.planka_panel_03;
            case 6:
            case 7:
                return R.drawable.planka_panel_04;
            case 8:
                return R.drawable.planka_panel_05;
            case 9:
            case 10:
                return R.drawable.planka_panel_06;
            case 1:
            case 2:
            default:
                return R.drawable.planka_panel_01;
        }
    }

    private int getExerciseNameResId(int intervalNumber) {
        switch (intervalNumber) {
            case 3:
            case 9:
            case 10:
                return R.string.exercise_elbow_plank;
            case 4:
            case 5:
                return R.string.exercise_raised_leg_plank;
            case 6:
            case 7:
                return R.string.exercise_side_plank;
            case 1:
            case 2:
            case 8:
            default:
                return R.string.exercise_basic_plank;
        }
    }

    private String getExerciseTimeText(int intervalNumber) {
        int exerciseSeconds = getIntervalSeconds() * getExerciseIntervalCount(intervalNumber);
        return getString(R.string.exercise_time, formatDurationText(exerciseSeconds));
    }

    private int getExerciseIntervalCount(int intervalNumber) {
        switch (intervalNumber) {
            case 1:
            case 2:
            case 4:
            case 5:
            case 6:
            case 7:
            case 9:
            case 10:
                return 2;
            case 3:
            case 8:
            default:
                return 1;
        }
    }

    private void updateControls() {
        intervalInput.setEnabled(!isRunning && !isPreparing);
        startButton.setEnabled(true);
        startButton.setText(isRunning || isPreparing ? "Пауза" : remainingMillis == 0L ? "Ещё раз" : "Старт");
        stopButton.setEnabled(isRunning || isPreparing);
    }

    private void updateKeepScreenOn() {
        if (isRunning || isPreparing) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            clearKeepScreenOn();
        }
    }

    private void clearKeepScreenOn() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private long getCurrentRemainingMillis() {
        if (!isRunning) {
            return remainingMillis;
        }
        return Math.max(0L, targetEndRealtime - SystemClock.elapsedRealtime());
    }

    private long getTotalMillisFromInput() {
        return getIntervalMillis() * INTERVAL_COUNT;
    }

    private long getIntervalMillis() {
        return getIntervalSeconds() * 1_000L;
    }

    private int getIntervalSeconds() {
        String value = intervalInput.getText().toString().trim();
        if (value.isEmpty()) {
            return DEFAULT_INTERVAL_SECONDS;
        }

        try {
            int seconds = Integer.parseInt(value);
            return Math.max(1, seconds);
        } catch (NumberFormatException ignored) {
            return DEFAULT_INTERVAL_SECONDS;
        }
    }

    private int getSavedIntervalSeconds() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        return Math.max(1, preferences.getInt(PREF_INTERVAL_SECONDS, DEFAULT_INTERVAL_SECONDS));
    }

    private void saveIntervalSecondsFromInput() {
        String value = intervalInput.getText().toString().trim();
        if (value.isEmpty()) {
            return;
        }

        try {
            int seconds = Math.max(1, Integer.parseInt(value));
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putInt(PREF_INTERVAL_SECONDS, seconds)
                    .apply();
        } catch (NumberFormatException ignored) {
        }
    }

    private void normalizeEmptyIntervalInput() {
        if (intervalInput.getText().toString().trim().isEmpty()) {
            intervalInput.setText(String.valueOf(DEFAULT_INTERVAL_SECONDS));
        }
    }

    private String formatDurationText(int totalSeconds) {
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;

        if (minutes == 0) {
            return getString(R.string.duration_seconds, seconds);
        }

        if (seconds == 0) {
            return getString(R.string.duration_minutes, minutes);
        }

        return getString(R.string.duration_minutes_seconds, minutes, seconds);
    }

    private String formatDuration(long millis) {
        long totalSeconds = Math.max(0L, millis + 999L) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;

        if (hours > 0L) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static class WeatherAnimationView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int weatherCode = -1;

        WeatherAnimationView(Context context) {
            super(context);
        }

        void setWeatherCode(int weatherCode) {
            this.weatherCode = weatherCode;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float width = getWidth();
            float height = getHeight();
            float phase = (SystemClock.uptimeMillis() % 3000L) / 3000f;

            if (isRainCode(weatherCode)) {
                drawCloud(canvas, width, height, phase);
                drawRain(canvas, width, height, phase);
            } else if (isSnowCode(weatherCode)) {
                drawCloud(canvas, width, height, phase);
                drawSnow(canvas, width, height, phase);
            } else if (isThunderCode(weatherCode)) {
                drawCloud(canvas, width, height, phase);
                drawLightning(canvas, width, height, phase);
            } else if (isCloudCode(weatherCode)) {
                drawSun(canvas, width, height, phase, true);
                drawCloud(canvas, width, height, phase);
            } else if (weatherCode == 0) {
                drawSun(canvas, width, height, phase, false);
            } else {
                drawCloud(canvas, width, height, phase);
                drawUnknownDots(canvas, width, height, phase);
            }

            postInvalidateOnAnimation();
        }

        private void drawSun(Canvas canvas, float width, float height, float phase, boolean offset) {
            float centerX = width * (offset ? 0.38f : 0.5f);
            float centerY = height * 0.42f;
            float radius = height * 0.20f;
            float rotation = phase * 360f;

            paint.setStrokeWidth(Math.max(4f, height * 0.045f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Color.rgb(245, 178, 49));
            for (int i = 0; i < 8; i++) {
                double angle = Math.toRadians(rotation + i * 45f);
                float inner = radius * 1.35f;
                float outer = radius * 1.75f;
                canvas.drawLine(
                        centerX + (float) Math.cos(angle) * inner,
                        centerY + (float) Math.sin(angle) * inner,
                        centerX + (float) Math.cos(angle) * outer,
                        centerY + (float) Math.sin(angle) * outer,
                        paint
                );
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(255, 205, 82));
            canvas.drawCircle(centerX, centerY, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawCloud(Canvas canvas, float width, float height, float phase) {
            float drift = (float) Math.sin(phase * Math.PI * 2.0) * width * 0.025f;
            float centerX = width * 0.5f + drift;
            float centerY = height * 0.48f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(222, 229, 238));
            canvas.drawCircle(centerX - width * 0.16f, centerY, height * 0.18f, paint);
            canvas.drawCircle(centerX, centerY - height * 0.07f, height * 0.24f, paint);
            canvas.drawCircle(centerX + width * 0.17f, centerY, height * 0.18f, paint);
            rect.set(centerX - width * 0.28f, centerY - height * 0.02f, centerX + width * 0.30f, centerY + height * 0.20f);
            canvas.drawRoundRect(rect, height * 0.12f, height * 0.12f, paint);

            paint.setColor(Color.rgb(169, 181, 197));
            paint.setStrokeWidth(Math.max(3f, height * 0.035f));
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawArc(rect, 12f, 156f, false, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawRain(Canvas canvas, float width, float height, float phase) {
            paint.setColor(Color.rgb(66, 133, 244));
            paint.setStrokeWidth(Math.max(4f, height * 0.04f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            float baseY = height * 0.68f;
            float travel = height * 0.22f;
            for (int i = 0; i < 5; i++) {
                float x = width * (0.34f + i * 0.08f);
                float y = baseY + ((phase + i * 0.18f) % 1f) * travel;
                canvas.drawLine(x, y, x - width * 0.025f, y + height * 0.12f, paint);
            }
        }

        private void drawSnow(Canvas canvas, float width, float height, float phase) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(118, 160, 209));
            float baseY = height * 0.68f;
            float travel = height * 0.20f;
            for (int i = 0; i < 6; i++) {
                float x = width * (0.32f + i * 0.075f);
                float y = baseY + ((phase + i * 0.14f) % 1f) * travel;
                canvas.drawCircle(x, y, height * 0.035f, paint);
            }
        }

        private void drawLightning(Canvas canvas, float width, float height, float phase) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(phase < 0.5f ? Color.rgb(255, 205, 82) : Color.rgb(230, 159, 35));
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(width * 0.50f, height * 0.62f);
            path.lineTo(width * 0.43f, height * 0.84f);
            path.lineTo(width * 0.51f, height * 0.80f);
            path.lineTo(width * 0.47f, height * 0.98f);
            path.lineTo(width * 0.60f, height * 0.73f);
            path.lineTo(width * 0.52f, height * 0.76f);
            path.close();
            canvas.drawPath(path, paint);
        }

        private void drawUnknownDots(Canvas canvas, float width, float height, float phase) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(90, 99, 112));
            for (int i = 0; i < 3; i++) {
                float alphaPhase = (phase + i * 0.2f) % 1f;
                paint.setAlpha((int) (90 + 165 * alphaPhase));
                canvas.drawCircle(width * (0.44f + i * 0.06f), height * 0.82f, height * 0.035f, paint);
            }
            paint.setAlpha(255);
        }

        private boolean isCloudCode(int code) {
            return code == 1 || code == 2 || code == 3 || code == 45 || code == 48;
        }

        private boolean isRainCode(int code) {
            return (code >= 51 && code <= 67) || code == 80 || code == 81 || code == 82;
        }

        private boolean isSnowCode(int code) {
            return (code >= 71 && code <= 77) || code == 85 || code == 86;
        }

        private boolean isThunderCode(int code) {
            return code == 95 || code == 96 || code == 99;
        }
    }

    private static class WeatherForecast {
        String source = "Open-Meteo";
        final int weatherCode;
        final String description;
        final double currentTemperature;
        final double minTemperature;
        final double maxTemperature;
        final int precipitationProbability;
        final double precipitationSum;
        String locationName = "";

        WeatherForecast(
                int weatherCode,
                String description,
                double currentTemperature,
                double minTemperature,
                double maxTemperature,
                int precipitationProbability,
                double precipitationSum
        ) {
            this.weatherCode = weatherCode;
            this.description = description;
            this.currentTemperature = currentTemperature;
            this.minTemperature = minTemperature;
            this.maxTemperature = maxTemperature;
            this.precipitationProbability = precipitationProbability;
            this.precipitationSum = precipitationSum;
        }
    }
}

package com.auras.orbit.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.auras.orbit.R;
import com.auras.orbit.providers.ProviderLinkLabelFormatter;
import java.util.LinkedHashSet;
import java.util.List;

/** Touch-first discovery screen; activity retains playback and cancellation ownership. */
// Programmatic-only: the constructor requires a complete playback request and actions.
@android.annotation.SuppressLint("ViewConstructor")
final class PhoneLinkDiscoveryView extends FrameLayout {
    private static final int BG = 0xff050709, WHITE = 0xfff3f4f1;
    private static final int MUTED = 0xffa2acb2, TEAL = 0xff55ceb8;
    final ImageView backdrop, poster;
    final Button primary, back;
    private final TextView count, qualities, providerStatus;
    private final boolean loading;

    PhoneLinkDiscoveryView(Context context, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, String provider, String status,
            boolean loading, Runnable primaryAction, Runnable backAction) {
        super(context);
        this.loading = loading;
        setTag("player_phone_link_discovery");
        setBackgroundColor(BG);
        backdrop = artwork("player_discovery_backdrop");
        addView(backdrop, new LayoutParams(-1, -1));
        View shade = new View(context);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xf5050709, 0xd0050709, 0x80050709}));
        addView(shade, new LayoutParams(-1, -1));
        View floor = new View(context);
        floor.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00050709, 0x40050709, 0xff050709}));
        addView(floor, new LayoutParams(-1, -1));

        LinearLayout page = column();
        page.setPadding(dp(20), dp(10), dp(20), dp(10));
        addView(page, new LayoutParams(-1, -1));
        LinearLayout brand = row();
        ImageView mark = new ImageView(context);
        mark.setImageResource(R.drawable.auras_orbit_mark);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brand.addView(mark, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout.LayoutParams lp = wrap();
        lp.leftMargin = dp(7);
        brand.addView(label("Orbit", 17, WHITE, true), lp);
        page.addView(brand, new LinearLayout.LayoutParams(-1, dp(28)));

        // The body can scroll on short displays; actions remain pinned.
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout middle = row();
        middle.setPadding(0, dp(4), 0, dp(4));
        scroll.addView(middle, new ScrollView.LayoutParams(-1, -2));
        poster = artwork("player_discovery_poster");
        poster.setBackground(shape(0xff172120, 8, 0xff364b4d));
        poster.setClipToOutline(true);
        middle.addView(poster, new LinearLayout.LayoutParams(dp(106), dp(159)));
        LinearLayout info = column();
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, -2, 1);
        ip.leftMargin = dp(16);
        middle.addView(info, ip);
        TextView title = label(media.title, 23, WHITE, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title, wrap());
        String episodeLine = episode.season >= 0 && episode.number >= 0
                ? "S" + episode.season + " · E" + episode.number : "";
        if (!episode.title.trim().isEmpty())
            episodeLine += (episodeLine.isEmpty() ? "" : " · ") + episode.title;
        if (!episodeLine.isEmpty()) {
            TextView ep = label(episodeLine, 13, MUTED, false);
            ep.setMaxLines(2);
            ep.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(ep, spaced(2));
        }
        LinearLayout heading = row();
        if (loading) {
            ProgressBar spinner = new ProgressBar(context);
            spinner.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
            spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(18), dp(18));
            sp.rightMargin = dp(8);
            heading.addView(spinner, sp);
        }
        heading.addView(label(loading ? status : "Links unavailable", 18, WHITE, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        info.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        count = label(loading ? getResources().getQuantityString(R.plurals.player_tv_discovery_links_found,0,0) : status, 14, loading ? TEAL : MUTED, true);
        count.setTag("player_discovery_count");
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(count, spaced(3));
        if (loading) {
            ProgressBar progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true);
            progress.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
            progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(4));
            pp.topMargin = dp(5);
            info.addView(progress, pp);
        }
        providerStatus = label(provider + (loading ? " · Scanning…" : " · No playable links"),
                13, MUTED, false);
        providerStatus.setTag("player_discovery_provider_status");
        providerStatus.setMaxLines(2);
        providerStatus.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(providerStatus, spaced(7));
        qualities = label(loading ? "Waiting for links" : "No links found", 13,
                loading ? TEAL : MUTED, true);
        qualities.setTag("player_discovery_qualities");
        qualities.setMaxLines(2);
        qualities.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(qualities, spaced(3));
        LinearLayout actions = row();
        primary = action(loading ? "Skip Loading (0)" : "Retry", primaryAction);
        primary.setTag(loading ? "player_skip_link_loading" : "player_discovery_retry");
        primary.setEnabled(!loading);
        back = action("Back", backAction);
        back.setTag("player_discovery_back");
        actions.addView(primary, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(48), 1);
        bp.leftMargin = dp(12);
        actions.addView(back, bp);
        page.addView(actions, new LinearLayout.LayoutParams(-1, dp(48)));
    }

    void updateProviderStatus(String status) {
        if (loading && !status.contentEquals(providerStatus.getText())) providerStatus.setText(status);
    }

    void updateProviders(PlaybackDiscoveryPresentation presentation) {
        providerStatus.setMaxLines(Integer.MAX_VALUE);
        String text=presentation.compact(presentation.rows.size());
        if(!text.contentEquals(providerStatus.getText()))providerStatus.setText(text);
    }

    void updateSources(List<PlaybackRequest.Source> sources) {
        if (!loading) return;
        int n = sources.size();
        String value = getResources().getQuantityString(R.plurals.player_tv_discovery_links_found,n,n);
        if (!value.contentEquals(count.getText())) count.setText(value);
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        boolean subtitles = false, audio = false;
        for (PlaybackRequest.Source source : sources) {
            ProviderLinkLabelFormatter.DisplayParts parts = source.providerLinkDisplayParts();
            if (parts != null && !parts.quality.isEmpty()) labels.add(parts.quality);
            subtitles |= !source.subtitles.isEmpty();
            audio |= !source.audioTracks.isEmpty();
        }
        StringBuilder summary = new StringBuilder();
        int shown = 0;
        for (String quality : labels) {
            if (shown++ >= 4) break;
            append(summary, quality);
        }
        if (subtitles) append(summary, "Subtitles");
        if (audio) append(summary, "Audio");
        String preview = summary.length() == 0
                ? (n == 0 ? "Waiting for links" : "Quality not specified") : summary.toString();
        if (!preview.contentEquals(qualities.getText())) qualities.setText(preview);
    }
    private static void append(StringBuilder summary, String value) {
        if (summary.length() > 0) summary.append(" · ");
        summary.append(value);
    }
    private Button action(String value, Runnable callback) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(value);
        button.setTextSize(15);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(6), 0, dp(6), 0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(0xff202629, 8, 0xff364347));
        states.addState(new int[]{}, shape(0xff24292e, 8, 0xff4a555a));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4055ceb8), states, null));
        button.setTextColor(new ColorStateList(new int[][]{
                new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{MUTED, WHITE}));
        button.setStateListAnimator(null);
        button.setOnClickListener(v -> callback.run());
        return button;
    }
    private ImageView artwork(String tag) {
        ImageView image = new ImageView(getContext());
        image.setTag(tag);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }
    private LinearLayout column() {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }
    private LinearLayout row() {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }
    private LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(-2, -2); }
    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams lp = wrap();
        lp.topMargin = dp(top);
        return lp;
    }
    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
    private GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(fill);
        result.setCornerRadius(dp(radius));
        result.setStroke(dp(1), stroke);
        return result;
    }
}

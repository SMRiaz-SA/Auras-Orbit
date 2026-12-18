package com.auras.orbit.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.auras.orbit.R;
import com.auras.orbit.providers.ProviderLinkLabelFormatter;
import java.util.LinkedHashSet;
import java.util.List;

/** TV-only, non-interactive discovery information with two remote-friendly actions. */
// Programmatic-only: the constructor requires a complete playback request and actions.
@android.annotation.SuppressLint("ViewConstructor")
final class TvLinkDiscoveryView extends FrameLayout {
    private static final int BG = 0xff050709, WHITE = 0xfff3f4f1;
    private static final int MUTED = 0xffa2acb2, TEAL = 0xff55ceb8;
    final ImageView backdrop, poster;
    final Button primary, back;
    private final TextView count, providerStatus, qualities, providerName;
    private boolean unified;
    private final ScrollView providerScroll;
    private final LinearLayout providerCard, providerTable, providerRows;
    private final float scale;
    private final boolean loading;

    TvLinkDiscoveryView(Context context, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, String provider, String status,
            boolean loading, Runnable primaryAction, Runnable backAction) {
        super(context);
        this.loading = loading;
        scale = Math.max(.65f, Math.min(1.25f, Math.min(
                getResources().getDisplayMetrics().widthPixels / 960f,
                getResources().getDisplayMetrics().heightPixels / 540f)
                / getResources().getDisplayMetrics().density));
        setTag("player_tv_link_discovery");
        setBackgroundColor(BG);
        backdrop = image("player_discovery_backdrop");
        addView(backdrop, new LayoutParams(-1, -1));
        View shade = new View(context);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xf0050709, 0xe0050709, 0x92050709}));
        addView(shade, new LayoutParams(-1, -1));
        View floor = new View(context);
        floor.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00050709, 0x00050709, 0xff050709}));
        addView(floor, new LayoutParams(-1, -1));

        LinearLayout page = column();
        page.setPadding(d(32), d(20), d(32), d(22));
        addView(page, new LayoutParams(-1, -1));
        LinearLayout brand = row();
        ImageView mark = new ImageView(context);
        mark.setImageResource(R.drawable.auras_orbit_mark);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        brand.addView(mark, new LinearLayout.LayoutParams(d(30), d(30)));
        TextView wordmark = label("Orbit", 22, WHITE, true);
        LinearLayout.LayoutParams wordParams = wrap();
        wordParams.leftMargin = d(8);
        brand.addView(wordmark, wordParams);
        TextView brandName = label("  |  Auras Orbit", 13, MUTED, false);
        brand.addView(brandName, wrap());
        page.addView(brand, new LinearLayout.LayoutParams(-1, d(34)));

        LinearLayout middle = row();
        middle.setGravity(Gravity.CENTER_VERTICAL);
        page.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        poster = image("player_discovery_poster");
        poster.setBackground(shape(0xff172120, 9, 0xff364b4d));
        poster.setClipToOutline(true);
        middle.addView(poster, new LinearLayout.LayoutParams(d(158), d(237)));
        LinearLayout info = column();
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0, -2, 1);
        infoParams.leftMargin = d(24);
        middle.addView(info, infoParams);

        TextView title = label(media.title, 32, WHITE, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title, wrap());
        String episodeLine = episode.season >= 0 && episode.number >= 0
                ? "Season " + episode.season + "  •  Episode " + episode.number : "";
        if (!episodeLine.isEmpty()) info.addView(label(episodeLine, 14, MUTED, false), spaced(4));
        if (!episode.title.trim().isEmpty()) {
            TextView episodeTitle = label(episode.title, 19, WHITE, true);
            episodeTitle.setSingleLine(true);
            episodeTitle.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(episodeTitle, spaced(3));
        }
        LinearLayout headline = row();
        if (loading) {
            ProgressBar spinner = new ProgressBar(context);
            spinner.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
            headline.addView(spinner, new LinearLayout.LayoutParams(d(26), d(26)));
        }
        TextView heading = label(loading ? status : "Links unavailable", 24, WHITE, true);
        LinearLayout.LayoutParams headingParams = wrap();
        if (loading) headingParams.leftMargin = d(12);
        headline.addView(heading, headingParams);
        info.addView(headline, spaced(20));
        count = label(loading ? getResources().getQuantityString(R.plurals.player_tv_discovery_links_found,0,0) : status, 14, MUTED, false);
        count.setTag("player_discovery_count");
        count.setMaxLines(loading ? 2 : 4);
        info.addView(count, spaced(5));
        if (loading) {
            ProgressBar bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(true);
            bar.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(d(350), d(7));
            barParams.topMargin = d(12);
            info.addView(bar, barParams);
        }
        LinearLayout details = row();
        details.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-1, -2);
        detailParams.topMargin = d(16);
        info.addView(details, detailParams);
        providerCard = column();
        providerCard.setPadding(d(13), d(10), d(13), d(10));
        providerCard.setBackground(shape(0xb5171b1f, 8, 0xff364347));
        details.addView(providerCard, new LinearLayout.LayoutParams(0, -2, 1));
        providerName = label(provider, 16, WHITE, true);
        providerName.setSingleLine(true);
        providerName.setEllipsize(TextUtils.TruncateAt.END);
        providerCard.addView(providerName, wrap());
        providerStatus = label(loading ? "Scanning…" : "No playable links", 13, MUTED, false);
        providerStatus.setTag("player_discovery_provider_status");
        providerScroll=new ScrollView(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (unified && View.MeasureSpec.getMode(heightSpec) != View.MeasureSpec.EXACTLY) {
                    int cap = d(180);
                    if (View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.AT_MOST)
                        cap = Math.min(cap, View.MeasureSpec.getSize(heightSpec));
                    heightSpec = View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        providerScroll.setId(View.generateViewId());
        providerScroll.setFocusable(false);
        providerScroll.setVerticalScrollBarEnabled(true);
        LinearLayout providerContent = column();
        providerScroll.addView(providerContent, new ScrollView.LayoutParams(-1, -2));
        providerContent.addView(providerStatus, new LinearLayout.LayoutParams(-1, -2));
        providerTable = column();
        providerTable.setTag("player_discovery_provider_table");
        providerTable.setVisibility(View.GONE);
        LinearLayout.LayoutParams tableParams = new LinearLayout.LayoutParams(-1, -2);
        tableParams.topMargin = d(4);
        providerContent.addView(providerTable, tableParams);
        ProviderTextRow header = new ProviderTextRow(true);
        header.setText("Provider", "Status", "Links", MUTED, MUTED, MUTED);
        providerTable.addView(header.layout, new LinearLayout.LayoutParams(-1, -2));
        View divider = new View(context);
        divider.setBackgroundColor(0xff364347);
        providerTable.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, d(1))));
        providerRows = column();
        providerRows.setTag("player_discovery_provider_rows");
        providerTable.addView(providerRows, new LinearLayout.LayoutParams(-1, -2));
        providerScroll.addOnLayoutChangeListener((v, l, t, right, bottom, ol, ot, oright, obottom) -> {
            if (unified) updateProviderScrollFocus();
        });
        LinearLayout.LayoutParams scrollParams=new LinearLayout.LayoutParams(-1,-2);
        scrollParams.topMargin=d(5);
        providerCard.addView(providerScroll,scrollParams);

        LinearLayout discovered = column();
        LinearLayout.LayoutParams discoveredParams = new LinearLayout.LayoutParams(0, -2, 1);
        discoveredParams.leftMargin = d(20);
        details.addView(discovered, discoveredParams);
        discovered.addView(label("Discovered links", 14, MUTED, true), wrap());
        qualities = label(loading ? "Waiting for links" : "No links found", 15, loading ? TEAL : MUTED, true);
        qualities.setTag("player_discovery_qualities");
        qualities.setMaxLines(2);
        qualities.setEllipsize(TextUtils.TruncateAt.END);
        qualities.setPadding(d(10), d(8), d(10), d(8));
        qualities.setBackground(shape(0x8024292e, 8, 0xff364347));
        discovered.addView(qualities, spaced(7));

        LinearLayout actions = row();
        actions.setGravity(Gravity.CENTER);
        primary = action(loading ? "Skip Loading (0)" : "Retry", primaryAction);
        primary.setTag(loading ? "player_skip_link_loading" : "player_discovery_retry");
        primary.setEnabled(!loading);
        back = action("Back", backAction);
        back.setTag("player_discovery_back");
        primary.setId(View.generateViewId());
        back.setId(View.generateViewId());
        primary.setNextFocusRightId(back.getId());
        back.setNextFocusLeftId(primary.getId());
        primary.setNextFocusLeftId(primary.getId());
        back.setNextFocusRightId(back.getId());
        for (Button b : new Button[]{primary, back}) {
            b.setNextFocusUpId(b.getId());
            b.setNextFocusDownId(b.getId());
        }
        actions.addView(primary, new LinearLayout.LayoutParams(d(235), d(48)));
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(d(235), d(48));
        backParams.leftMargin = d(16);
        actions.addView(back, backParams);
        page.addView(actions, new LinearLayout.LayoutParams(-1, d(52)));
        TextView help = label(loading ? "Skip Loading starts playback with currently discovered links."
                : "Retry the provider or return to title details.", 12, MUTED, false);
        help.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams helpParams = new LinearLayout.LayoutParams(-1, -2);
        helpParams.topMargin = d(8);
        page.addView(help, helpParams);
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) restoreActionFocus();
    }

    private void restoreActionFocus() {
        View focused = findFocus();
        if (focused == null || !focused.isEnabled() || !focused.isShown()) {
            (primary.isEnabled() ? primary : back).requestFocus();
        }
    }

    void updateProviderStatus(String status) {
        if (loading && !status.contentEquals(providerStatus.getText())) providerStatus.setText(status);
    }

    void updateProviders(PlaybackDiscoveryPresentation presentation) {
        if (!unified) {
            unified = true;
            providerName.setText(R.string.player_discovery_providers);
            providerStatus.setTextSize(11 * scale);
            providerStatus.setMaxLines(Integer.MAX_VALUE);
            // Give the three text columns enough room without changing the surrounding screen.
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) providerCard.getLayoutParams();
            params.weight = 1.65f;
            providerCard.setLayoutParams(params);
            providerTable.setVisibility(View.VISIBLE);
        }
        String summary = presentation.summary();
        if (!summary.contentEquals(providerStatus.getText())) providerStatus.setText(summary);

        int size = presentation.rows.size();
        while (providerRows.getChildCount() > size)
            providerRows.removeViewAt(providerRows.getChildCount() - 1);
        for (int i = 0; i < size; i++) {
            ProviderTextRow textRow;
            if (i < providerRows.getChildCount()) {
                textRow = (ProviderTextRow) providerRows.getChildAt(i).getTag();
            } else {
                textRow = new ProviderTextRow(false);
                textRow.layout.setTag(textRow);
                providerRows.addView(textRow.layout, new LinearLayout.LayoutParams(-1, -2));
            }
            PlaybackDiscoveryPresentation.Row item = presentation.rows.get(i);
            String status = item.state + (item.cached ? " (cached)" : "");
            boolean active = "Matching".equals(item.state) || "Resolving".equals(item.state);
            int statusColor = active || item.accepted > 0 ? TEAL : MUTED;
            textRow.setText(item.name, status, Integer.toString(item.accepted),
                    WHITE, statusColor, item.accepted > 0 ? TEAL : MUTED);
        }
        providerScroll.post(this::updateProviderScrollFocus);
    }

    private void updateProviderScrollFocus() {
        boolean overflow = providerScroll.canScrollVertically(1) || providerScroll.canScrollVertically(-1);
        boolean hadFocus = providerScroll.hasFocus();
        providerScroll.setFocusable(overflow);
        primary.setNextFocusUpId(overflow ? providerScroll.getId() : primary.getId());
        back.setNextFocusUpId(overflow ? providerScroll.getId() : back.getId());
        providerScroll.setNextFocusDownId(primary.isEnabled() ? primary.getId() : back.getId());
        if (!overflow && hadFocus) (primary.isEnabled() ? primary : back).requestFocus();
    }

    /** Three shared column widths, with ordinary proportional text rather than padded strings. */
    private final class ProviderTextRow {
        final LinearLayout layout = row();
        final TextView name, status, links;

        ProviderTextRow(boolean heading) {
            layout.setMinimumHeight(d(16));
            layout.setFocusable(false);
            name = cell(heading);
            status = cell(heading);
            links = cell(heading);
            name.setTag("player_discovery_row_name");
            status.setTag("player_discovery_row_status");
            links.setTag("player_discovery_row_links");
            name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            status.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            links.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1.15f);
            nameParams.rightMargin = d(8);
            layout.addView(name, nameParams);
            LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(0, -2, 1f);
            statusParams.rightMargin = d(6);
            layout.addView(status, statusParams);
            layout.addView(links, new LinearLayout.LayoutParams(d(38), -2));
        }

        private TextView cell(boolean heading) {
            TextView text = label("", 11, MUTED, heading);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setIncludeFontPadding(false);
            text.setFocusable(false);
            return text;
        }

        void setText(String provider, String state, String count, int nameColor, int statusColor, int countColor) {
            updateCell(name, provider, nameColor);
            updateCell(status, state, statusColor);
            updateCell(links, count, countColor);
        }

        private void updateCell(TextView cell, String value, int color) {
            if (!value.contentEquals(cell.getText())) cell.setText(value);
            if (cell.getCurrentTextColor() != color) cell.setTextColor(color);
        }
    }

    void updateSources(List<PlaybackRequest.Source> sources) {
        if (!loading) return;
        int n = sources.size();
        String countLabel=getResources().getQuantityString(R.plurals.player_tv_discovery_links_found,n,n);
        if(!countLabel.contentEquals(count.getText()))count.setText(countLabel);
        if (!unified) providerStatus.setText(getResources().getQuantityString(R.plurals.player_tv_discovery_scanning, n, n));
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        boolean subtitles = false;
        boolean audio = false;
        for (PlaybackRequest.Source source : sources) {
            ProviderLinkLabelFormatter.DisplayParts parts = source.providerLinkDisplayParts();
            if (parts != null && !parts.quality.isEmpty()) labels.add(parts.quality);
            subtitles |= !source.subtitles.isEmpty();
            audio |= !source.audioTracks.isEmpty();
        }
        StringBuilder preview = new StringBuilder();
        int shown = 0;
        for (String value : labels) {
            if (shown++ >= 4) break;
            if (preview.length() > 0) preview.append("  •  ");
            preview.append(value);
        }
        if (subtitles) {
            if (preview.length() > 0) preview.append("  •  ");
            preview.append("Subtitles");
        }
        if (audio) {
            if (preview.length() > 0) preview.append("  •  ");
            preview.append("Audio");
        }
        qualities.setText(preview.length() == 0
                ? (n == 0 ? "Waiting for links" : "Quality not specified") : preview.toString());
    }

    private Button action(String value, Runnable run) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(value);
        button.setTextSize(17 * scale);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setPadding(d(12), 0, d(12), 0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(0xff202629, 8, 0xff364347));
        states.addState(new int[]{android.R.attr.state_focused}, shape(0xff125653, 8, TEAL));
        states.addState(new int[0], shape(0xff24292e, 8, 0xff4a555a));
        button.setBackground(states);
        button.setStateListAnimator(null);
        button.setTextColor(new ColorStateList(new int[][]{
                new int[]{-android.R.attr.state_enabled}, new int[0]}, new int[]{MUTED, WHITE}));
        button.setOnClickListener(v -> run.run());
        return button;
    }

    private ImageView image(String tag) {
        ImageView result = new ImageView(getContext());
        result.setTag(tag);
        result.setScaleType(ImageView.ScaleType.CENTER_CROP);
        result.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return result;
    }

    private TextView label(String value, float size, int color, boolean bold) {
        TextView text = new TextView(getContext());
        text.setText(value);
        text.setTextSize(size * scale);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(getContext());
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private LinearLayout row() {
        LinearLayout result = new LinearLayout(getContext());
        result.setOrientation(LinearLayout.HORIZONTAL);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(-2, -2); }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams result = wrap();
        result.topMargin = d(top);
        return result;
    }

    private int d(float value) {
        return Math.round(value * scale * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(d(radius));
        drawable.setStroke(d(1.5f), stroke);
        return drawable;
    }
}

package com.auras.orbit.player;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.InputType;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.util.LruCache;
import android.util.Rational;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.RequiresApi;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.view.WindowCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.media3.common.C;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.Presentation;
import androidx.media3.inspector.frame.FrameExtractor;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;

import com.auras.orbit.OrbitApplication;
import com.auras.orbit.performance.OrbitStartupDiagnostics;
import com.auras.orbit.R;
import com.auras.orbit.artwork.ArtworkRepository;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.metadata.TmdbTrailerRepositoryKt;
import com.auras.orbit.providers.Cs3PlaybackHooks;
import com.auras.orbit.providers.PlaybackTargetIdentity;
import com.auras.orbit.providers.ResolvedProviderTarget;
import com.auras.orbit.providers.UnifiedPlaybackDiscovery;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderBatch;
import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderOperationCoordinator;
import com.auras.orbit.providers.ProviderOutcome;
import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkLabelFormatter;
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities;
import com.lagradost.cloudstream3.subtitles.SubtitleResource;
import com.lagradost.cloudstream3.syncproviders.AccountManager;
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.Proxy;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;

import com.google.common.util.concurrent.ListenableFuture;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dns;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * One fullscreen player implementation for phone, Android TV, provider streams, and Jellyfin.
 * This activity owns Orbit's Media3 integration and its use of the documented unstable player,
 * track-selection, subtitle, extractor, and frame-inspection APIs.
 */
@UnstableApi
public final class OrbitPlayerActivity extends Activity {
    private static final String TORRENT_AUTH_HEADER = "X-Orbit-Torrent-Token";
    private static final int SCREEN = Color.rgb(5, 7, 9);
    private static final int SURFACE = Color.rgb(23, 27, 31);
    private static final int SURFACE_HI = Color.rgb(36, 41, 46);
    private static final int TEAL = Color.rgb(85, 206, 184);
    private static final int TEXT = Color.rgb(243, 244, 241);
    private static final int MUTED = Color.rgb(162, 172, 178);
    private static final int RATING_STAR_GOLD = Color.rgb(242, 193, 78);
    private static final int CHEVRON_COLOR = Color.rgb(137, 147, 155);
    private static final long CONTROL_TIMEOUT_MS = 5_500L;
    private static final long PROGRESS_INTERVAL_MS = 5_000L;
    private static final int MAX_LOGO_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LOGO_REDIRECTS = 5;
    private static final int MAX_EPISODE_STILL_BYTES = 6 * 1024 * 1024;
    private static final long MAX_EPISODE_STILL_LOAD_MS = 6_000L;
    private static final int MAX_EPISODE_ARTWORK_RETRIES = 3;
    private static final long EPISODE_ARTWORK_RETRY_DELAY_MS = 350L;
    private static final Pattern NUMERIC_SCORE = Pattern.compile("(?<![0-9])(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?![0-9])");
    private static final ExecutorService LOGO_EXECUTOR = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), runnable -> {
        Thread thread = new Thread(runnable, "orbit-player-logo");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());
    private static final ExecutorService TORRENT_FETCH_EXECUTOR = new ThreadPoolExecutor(
            1, 2, 60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), runnable -> {
        Thread thread = new Thread(runnable, "orbit-torrent-metainfo");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());
    private static final LruCache<String, Bitmap> EPISODE_STILL_CACHE =
            new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount());
        }
    };

    private static final Map<String, PlaybackObserver> OBSERVERS = new ConcurrentHashMap<>();
    private static final Map<String, PendingPlayback> PENDING_REQUESTS = new ConcurrentHashMap<>();
    private static int pendingShellReturnOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private static final long REQUEST_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_PENDING_REQUESTS = 64;
    private static final int MAX_OBSERVERS = 64;
    private static final int MAX_ONLINE_SUBTITLE_RESOURCES = 30;
    private static final String PROVIDER_SOURCE_ROW_FOCUS_PREFIX = "provider_source_row:";
    private static final int TORRENT_STREAM_READ_TIMEOUT_SECONDS = 120;
    private static final int REQUEST_OPEN_SUBTITLE_DOCUMENT = 7314;
    private static final String PLAYER_PREFERENCES = "orbit_player_preferences_v1";
    private static final String AUTO_PIP_PREFERENCE = "automatic_picture_in_picture";
    private static final String ACTION_PIP_TOGGLE = "com.auras.orbit.player.PIP_TOGGLE";
    private static final String ACTION_PIP_REWIND = "com.auras.orbit.player.PIP_REWIND";
    private static final String ACTION_PIP_FORWARD = "com.auras.orbit.player.PIP_FORWARD";
    private static final String ACTION_PIP_NEXT = "com.auras.orbit.player.PIP_NEXT";
    private static final int PIP_REQUEST_TOGGLE = 7315;
    private static final int PIP_REQUEST_REWIND = 7316;
    private static final int PIP_REQUEST_FORWARD = 7317;
    private static final int PIP_REQUEST_NEXT = 7318;
    private static final Object PIP_ACTIVITY_LOCK = new Object();
    private static WeakReference<OrbitPlayerActivity> activePipActivity = new WeakReference<>(null);

    /** Associates provider-declared display fields with this in-process playback source. */
    public static void registerProviderSourceMetadata(PlaybackRequest.Source source,
            ProviderLinkCandidate candidate, String providerName, String format) {
        if (source == null || candidate == null) return;
        source.setProviderLinkMetadata(candidate.name, candidate.source, candidate.quality,
                format, providerName);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object episodeArtworkLoadsLock = new Object();
    private final Set<String> resumeEpisodeArtworkAttempts = ConcurrentHashMap.newKeySet();
    private final Map<ImageView, EpisodeArtworkLoad> episodeArtworkLoads =
            new IdentityHashMap<>();
    private final Runnable hideControlsTask = () -> setControlsVisible(false);
    private final Runnable timelineRefreshTask = new Runnable() {
        @Override public void run() {
            if (!shouldRefreshTimeline()) return;
            updateTimeAndPrompts();
            main.postDelayed(this, PlayerTimelineRefreshPolicy.refreshIntervalMs());
        }
    };
    private final Runnable progressTask = new Runnable() {
        @Override public void run() {
            if (player != null && request != null) {
                if (!currentEpisodeCompletionRecorded) {
                    saveProgress();
                    sendObserverProgress();
                }
                maybePreloadNextLinks();
                if (!request.ephemeral) main.postDelayed(this, PROGRESS_INTERVAL_MS);
            }
        }
    };

    private PlaybackRequest request;
    private List<PlaybackRequest.SkipSegment> activeSkipSegments = Collections.emptyList();
    private List<PlaybackRequest.SkipSegment> discoveredSkipSegments = Collections.emptyList();
    private Future<?> skipSegmentLookupTask;
    private int skipSegmentLookupGeneration;
    private boolean skipSegmentLookupWaitingForDuration;
    private DeferredProviderPlayback deferredProviderPlayback;
    private DeferredTrailerPlayback deferredTrailerPlayback;
    private DeferredTrailerCompletion deferredTrailerCompletion;
    private Future<?> trailerResolutionTask;
    private int trailerResolutionGeneration;
    private ProviderOperationCoordinator providerOperationCoordinator;
    private ProviderBatch<ProviderLinkResult> providerLinksBatch;
    private ProviderBatch<?> continueResumeBatch;
    private java.util.concurrent.Future<?> continueResumePreparation;
    private int continueResumeStep;
    private static final ThreadPoolExecutor RESUME_PREPARATION = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), runnable -> {
        Thread thread = new Thread(runnable, "orbit-resume-preparation");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());
    private final PlaybackRequest.OwnedSourceProjection discoveryProjection=new PlaybackRequest.OwnedSourceProjection();
    private ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> unifiedInitialBatch;
    private ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> unifiedQueuedBatch;
    private ResolvedProviderTarget joinedUnifiedPreload;
    private List<MediaProvider> unifiedProviders = Collections.emptyList();
    private com.auras.orbit.providers.MediaItem unifiedDetails;
    private final Set<MediaProvider> refreshedUnifiedOwners =
            Collections.newSetFromMap(new IdentityHashMap<MediaProvider, Boolean>());
    private final Set<MediaProvider> expiredUnifiedOwners =
            Collections.newSetFromMap(new IdentityHashMap<MediaProvider, Boolean>());
    private Button skipLinkLoadingButton;
    private TvLinkDiscoveryView tvLinkDiscoveryView;
    private PhoneLinkDiscoveryView phoneLinkDiscoveryView;
    private EpisodeArtworkLoad tvLinkArtworkLoad, tvLinkBackdropLoad;
    private Button queuedSkipLinkLoadingButton;
    private boolean initialLinkHandoffStarted;
    private String activeLinkPayload;
    private MediaProvider activeLinkProvider;
    private boolean activeLinksFromCache;
    private boolean refreshedExhaustedLinks;
    private boolean refreshingExhaustedLinks;
    private long freshExtractionPosition;
    private ProviderBatch<ProviderLinkResult> recoveryLinksBatch;
    private int recoveryGeneration;
    private String preloadAttemptedEpisode = "";
    private NextLinkPreload nextLinkPreload;

    private static final class NextLinkPreload {
        final MediaProvider provider;
        final String profile, payload;
        final NextEpisodePreloadIdentity identity;
        ProviderBatch<ProviderLinkResult> batch;
        int joinedGeneration;
        long completedAt;
        Runnable expiryTask;
        NextLinkPreload(MediaProvider provider, String profile, PlaybackRequest.QueueItem target) {
            this.provider = provider; this.profile = profile; this.payload = target.providerData;
            this.identity = new NextEpisodePreloadIdentity(provider, profile, target.media.stableId,
                    target.episode.id, target.providerData);
        }
        boolean matches(MediaProvider candidate, String profile, PlaybackRequest.QueueItem target) {
            return target != null && identity.matches(candidate, profile, target.media.stableId,
                    target.episode.id, target.providerData, completedAt, SystemClock.elapsedRealtime());
        }
    }
    private int providerResolutionGeneration;
    private boolean providerResolutionTerminal = true;
    private ProviderBatch<ProviderLinkResult> queuedEpisodeLinksBatch;
    private int queuedEpisodeResolutionGeneration;
    private QueuedEpisodeResolution queuedEpisodeResolution;
    private MediaProvider playbackProviderRegistration;
    private PlaybackRequest.Source currentSource;
    private PlaybackRequest.Source dialogSource;
    private long sourceAttemptStartedMs;
    private long sourceAttemptSequence;
    private boolean sourceAttemptReadyLogged;
    private boolean sourceAttemptFrameLogged;
    private final Set<String> attemptedSourceIds = new HashSet<>();
    private final Set<String> failedSourceIds = new HashSet<>();
    private boolean sourceFailoverPending;
    private boolean playerErrorHandledForCurrentLoad;
    private long pendingSourceFailoverPositionMs;
    private String pendingSourceFailureMessage;
    private String retryingSourceFailureMessage;
    private int liveNetworkRetryAttempts;
    private int liveWindowRecoveryAttempts;
    private String liveRecoverySourceId = "";
    private String liveRecoveryItemKey = "";
    private int liveRetryGeneration;
    private Runnable liveRetryTask;
    private boolean liveRetryReady;
    private String pendingLiveRetrySourceId = "";
    private String pendingLiveRetryItemKey = "";
    private long pendingLiveRetryPositionMs;
    private Cs3PlaybackHooks activeVerifierHooks;
    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private OrbitStartupDiagnostics.AsyncToken deferredProviderResolutionTrace;
    private OrbitStartupDiagnostics.AsyncToken firstRenderedFrameTrace;
    private OrbitStartupDiagnostics.AsyncToken firstStreamLoadTrace;
    private boolean firstDeferredProviderLinkMarked;
    private boolean firstStreamLoadCompleted;
    private boolean firstVideoDecoderInitializedMarked;
    private boolean firstMediaReadyMarked;
    private LocalLibraryStore libraryStore;

    private FrameLayout root;
    private WebView youtubeTrailerWebView;
    private FrameLayout youtubeTrailerRoot;
    private View youtubeTrailerCustomView;
    private WebChromeClient.CustomViewCallback youtubeTrailerCustomViewCallback;
    private PlayerView playerView;
    private View controlsScrim;
    private LinearLayout topBar;
    private Button pictureInPictureButton;
    private View restartButton;
    private FrameLayout nextEpisodeButton;
    private FrameLayout episodeCatalogueButton;
    private View episodeDrawerBackdrop;
    private LinearLayout episodeDrawerPanel;
    private RecyclerView episodeDrawerRows;
    private LinearLayout episodeDrawerSeasonChoices;
    private EpisodeDrawerAdapter episodeDrawerAdapter;
    private int episodeDrawerSeason = Integer.MIN_VALUE;
    private boolean episodeDrawerPlayWhenReady;
    private int episodeArtworkGeneration;
    private volatile RetainedEpisodeArtwork retainedResumeEpisodeArtwork;
    private final Map<Long, String> episodeDrawerTmdbArtwork = new HashMap<>();
    private final Set<Integer> episodeDrawerTmdbArtworkCheckedSeasons = new HashSet<>();
    private LinearLayout topActions;
    private LinearLayout bottomBar;
    private LinearLayout bottomActions;
    private LinearLayout centerControls;
    private TextView titleView;
    private TextView episodeView;
    private TextView bottomEpisodeView;
    private TextView bottomSourceView;
    private TextView infoView;
    private LinearLayout televisionMetadataBlock;
    private TextView televisionFactsView;
    private TextView televisionSynopsisView;
    private ImageView mediaLogoView;
    private ImageView phoneBrandMark;
    private Future<?> logoLoadTask;
    private volatile HttpURLConnection logoConnection;
    private volatile int logoLoadGeneration;
    private String displayedLogoUri = "";
    private TextView statusView;
    private TextView promptButton;
    private TextView playPauseButton;
    private TextView currentTimeView;
    private TextView durationView;
    private TextView seekTargetTimeView;
    private ImageView seekPreviewFrameView;
    private PhonePlayerChrome.SeekPreview seekPreviewBlock;
    private SeekBar seekBar;
    private Button captionsButton;
    private Button sourcesButton;
    private Button phonePlaybackSpeedButton;
    private Button phoneScreenFitButton;
    private Button phoneSubtitleDelayDecreaseButton;
    private Button phoneSubtitleDelayIncreaseButton;
    private TextView phoneSubtitleDelayValue;
    private Dialog sourcesDialog;
    private Dialog audioTracksDialog;
    private Dialog televisionSubtitleDelayDialog;
    private RecyclerView providerSourceRows;
    private ProviderSourceAdapter providerSourceAdapter;
    private LinearLayoutManager providerSourceLayoutManager;
    private LinearLayout providerSubtitleRows;
    private TextView providerSelectionCaption;
    private TextView providerSourceHeading;
    private int providerDialogApplyButtonId = View.NO_ID;
    private int providerSourceRefreshGeneration;
    private String providerSubtitleRowsSourceId = "";
    private String providerSubtitleRowsActiveSourceId = "";
    private String providerSubtitleRowsSelectionId = "";
    private List<PlaybackRequest.Subtitle> providerSubtitleRowsSnapshot = Collections.emptyList();
    private int providerSubtitleRowsUnsupportedCount = -1;
    private Button televisionSpeedButton;
    private Button televisionFitButton;
    private Button televisionSubtitleDelayButton;
    private TextView televisionSubtitleDelayValue;
    private float playbackSpeed = 1f;
    private long subtitleDelayMs;
    private int screenFitMode = AspectRatioFrameLayout.RESIZE_MODE_FIT;
    private boolean television;
    private Object api33BackCallback;
    private int returnOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
    private boolean controlsVisible = true;
    private boolean activityResumed;
    private boolean pictureInPictureMode;
    private boolean seeking;
    private GestureDetector phonePlayerGestureDetector;
    private FrameExtractor seekPreviewFrameExtractor;
    private ListenableFuture<FrameExtractor.Frame> seekPreviewFrameFuture;
    private Runnable seekPreviewFrameTask;
    private int seekPreviewGeneration;
    private long seekPreviewTargetMs;
    private long lastSeekFrameRequestElapsedMs;
    private String seekPreviewSourceKey = "";
    private boolean seekPreviewFramesUnavailable;
    private Bitmap seekPreviewBitmap;
    private boolean wasPlayingBeforePause;
    private boolean lifecyclePaused;
    private boolean activityStopNotified;
    private boolean startedForCurrentItem;
    private boolean observerReadyForCurrentItem;
    private boolean lastSourceFailed;
    private boolean itemEndHandled;
    private boolean currentEpisodeCompletionRecorded;
    private boolean continuationCompletionPersisted;
    private boolean resumeSourceBindingActive;
    private boolean resumeRequiresExplicitSourceSelection;
    private boolean resumeHasReachedReady;
    private String resumePinnedProviderId = "";
    private String resumePinnedSourceFingerprint = "";
    private boolean queuedEpisodeNaturalEndPending;
    private boolean restoreNextEpisodeFocus;
    private boolean restoreRestartFocus;
    private boolean torrentSessionReleased;
    private boolean torrentSessionCleanupAttempted;
    private OrbitTorrentEngine.Session activeProviderTorrentSession;
    private final List<PlaybackRequest.Source> exactTorrentReleaseSources = new ArrayList<>();
    private TorrentMetainfoFetcher.Cancellation activeProviderTorrentFetch;
    private PlaybackRequest.Source resolvedProviderTorrentSource;
    private String activeProviderTorrentSourceId = "";
    private String activeProviderTorrentInput = "";
    private String activePromptId = "";
    private String pendingSubtitleId = "";
    private String selectedSubtitleId = "";
    private String dialogSubtitleId = "";
    private final Set<String> unrecognizedProviderSubtitleKeys = new HashSet<>();
    private boolean subtitlesEnabled;
    private boolean automaticSubtitleSelectionApplied;
    private boolean manualSubtitleChoiceMade;
    private String selectedExternalAudioTrackId = "";
    private String pendingNativeAudioGroupId = "";
    private int pendingNativeAudioTrackIndex = -1;
    private Tracks.Group externalAudioTrackGroup;
    private boolean pendingExternalAudioTrackSelection;
    private boolean pendingNativeAudioTrackSelection;
    private boolean nativeAudioTrackSelected;
    private boolean pendingVideoTrackSelection;
    private String pendingVideoTrackGroupId = "";
    private int pendingVideoTrackIndex = -1;

    /** Observer callbacks execute on the player Activity's main thread. */
    public interface PlaybackObserver {
        /** Called when Media3 reports the selected item as ready; source changes may report again. */
        void onPlaybackReady(PlaybackSnapshot snapshot);
        /** Called once when playback first starts for each queued item. */
        void onPlaybackStarted(PlaybackSnapshot snapshot);
        /** Called every five seconds and immediately after seeks and pauses. */
        void onPlaybackProgress(PlaybackSnapshot snapshot);
        /** Called for a recoverable source error; a later source choice can continue playback. */
        void onPlaybackError(PlaybackSnapshot snapshot);
        /** Called when an item completes or the player Activity ends. */
        void onPlaybackStopped(PlaybackSnapshot snapshot, StopReason reason);
    }

    /** Final reason for an episode or player session stop. */
    public enum StopReason { COMPLETED, USER_EXIT, FAILURE }

    /** Playback metadata suitable for server reporting; this value never contains URLs or headers. */
    public static final class PlaybackSnapshot {
        public final String sessionKey, profileId, stableId, providerId, title, mediaType;
        public final String episodeId, episodeTitle;
        public final int season, episodeNumber;
        public final long positionMs, durationMs;
        public final boolean isPlaying;

        private PlaybackSnapshot(String sessionKey, PlaybackRequest request, long positionMs,
                long durationMs, boolean isPlaying) {
            this.sessionKey = sessionKey;
            this.profileId = request.profileId;
            this.stableId = request.media.stableId;
            this.providerId = request.media.providerId;
            this.title = request.media.title;
            this.mediaType = request.media.mediaType;
            this.episodeId = request.episode.id;
            this.episodeTitle = request.episode.title;
            this.season = request.episode.season;
            this.episodeNumber = request.episode.number;
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
            this.isPlaying = isPlaying;
        }
    }

    /** Registers a process-local observer and returns a random request correlation key. */
    public static String registerPlaybackObserver(PlaybackObserver observer) {
        if (observer == null) throw new IllegalArgumentException("Playback observer is required.");
        String key = UUID.randomUUID().toString();
        synchronized (OBSERVERS) {
            if (OBSERVERS.size() >= MAX_OBSERVERS) {
                throw new IllegalStateException("Too many playback observers are registered.");
            }
            OBSERVERS.put(key, observer);
        }
        return key;
    }

    /** Release a key if the caller registered an observer but did not launch playback. */
    public static void unregisterPlaybackObserver(String key) {
        if (key != null && !key.isEmpty()) OBSERVERS.remove(key);
    }

    /** The Intent contains only this random, one-use key; stream URLs and headers stay in process memory. */
    static Intent createPlaybackIntent(Context context, PlaybackRequest request) {
        if (context == null || request == null) throw new IllegalArgumentException("Playback context and request are required.");
        return createPendingPlaybackIntent(context, new PendingPlayback(request, null, null,
                null, SystemClock.elapsedRealtime()));
    }

    /** Keeps a live provider registration for catalogue selection from resolved launches. */
    public static Intent createPlaybackIntent(Context context, PlaybackRequest request,
            MediaProvider provider) {
        if (context == null || request == null || provider == null
                || provider.descriptor() == null) {
            throw new IllegalArgumentException("Provider playback context is incomplete.");
        }
        return createPendingPlaybackIntent(context, new PendingPlayback(request, null, null,
                provider, SystemClock.elapsedRealtime()));
    }

    /** Opens Orbit Player before resolving a provider's movie or episode links. */
    public static Intent createDeferredProviderPlaybackIntent(Context context, String profileId,
            MediaProvider provider, String providerItemId, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, long initialPositionMs,
            ProviderAvailabilityCheck availabilityCheck) {
        return createDeferredProviderPlaybackIntent(context, profileId, provider, providerItemId,
                media, episode, initialPositionMs, Collections.emptyList(),
                Collections.emptyList(), availabilityCheck);
    }

    /** Opens Orbit Player with a bounded set of lazily resolved following episodes. */
    public static Intent createDeferredProviderPlaybackIntent(Context context, String profileId,
            MediaProvider provider, String providerItemId, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, long initialPositionMs,
            List<PlaybackRequest.QueueItem> queue,
            ProviderAvailabilityCheck availabilityCheck) {
        return createDeferredProviderPlaybackIntent(context, profileId, provider, providerItemId,
                media, episode, initialPositionMs, queue, Collections.emptyList(),
                availabilityCheck);
    }

    /** Opens the player with a separately bounded full episode list and capped Next queue. */
    public static Intent createDeferredProviderPlaybackIntent(Context context, String profileId,
            MediaProvider provider, String providerItemId, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, long initialPositionMs,
            List<PlaybackRequest.QueueItem> queue,
            List<PlaybackRequest.EpisodeCatalogueItem> episodeCatalogue,
            ProviderAvailabilityCheck availabilityCheck) {
        if (context == null || provider == null || provider.descriptor() == null
                || providerItemId == null || providerItemId.trim().isEmpty()
                || media == null || availabilityCheck == null) {
            throw new IllegalArgumentException("A provider playback request is incomplete.");
        }
        DeferredProviderPlayback deferred = new DeferredProviderPlayback(profileId, provider,
                providerItemId, media, episode, initialPositionMs, queue, episodeCatalogue,
                availabilityCheck);
        return createPendingPlaybackIntent(context, new PendingPlayback(null, deferred, null,
                null, SystemClock.elapsedRealtime()));
    }

    /** In-process handoff of the exact original details and active provider snapshot. */
    public static Intent createUnifiedProviderPlaybackIntent(Context context, String profileId,
            MediaProvider provider, String payload, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, long initialPositionMs,
            List<PlaybackRequest.QueueItem> queue,
            List<PlaybackRequest.EpisodeCatalogueItem> catalogue,
            ProviderAvailabilityCheck availabilityCheck, List<MediaProvider> providers,
            com.auras.orbit.providers.MediaItem details) {
        return createUnifiedProviderPlaybackIntent(context, profileId, provider, payload, media,
                episode, initialPositionMs, queue, catalogue, availabilityCheck, providers, details, null);
    }

    /** Optional in-process Details artwork snapshot; never serialized or written to history. */
    public static Intent createUnifiedProviderPlaybackIntent(Context context, String profileId,
            MediaProvider provider, String payload, PlaybackRequest.MediaMetadata media,
            PlaybackRequest.EpisodeMetadata episode, long initialPositionMs,
            List<PlaybackRequest.QueueItem> queue,
            List<PlaybackRequest.EpisodeCatalogueItem> catalogue,
            ProviderAvailabilityCheck availabilityCheck, List<MediaProvider> providers,
            com.auras.orbit.providers.MediaItem details, DiscoveryArtwork artwork) {
        if (details == null || providers == null || !providers.contains(provider))
            throw new IllegalArgumentException("Current provider details required");
        DeferredProviderPlayback deferred = new DeferredProviderPlayback(profileId, provider,
                payload == null ? "" : payload, media, episode, initialPositionMs, queue,
                catalogue, availabilityCheck);
        deferred.providers = Collections.unmodifiableList(new ArrayList<>(providers));
        deferred.details = details;
        deferred.discoveryArtwork = artwork;
        return createPendingPlaybackIntent(context, new PendingPlayback(null, deferred, null,
                null, SystemClock.elapsedRealtime()));
    }

    /** One-shot in-process resume handoff. A locator is never treated as extraction payload. */
    public static Intent createContinueResumeIntent(Context context, String profileId,
            MediaProvider provider, List<MediaProvider> providers, SavedTitle saved,
            com.auras.orbit.providers.ProviderDetailsMemoryCache cache) {
        ContinueResumeTarget target = new ContinueResumeTarget(saved, cache);
        if (provider == null || provider.descriptor() == null || !provider.descriptor().details
                || !provider.descriptor().id.equals(saved.sourceId) || providers == null
                || !providers.contains(provider) || !profileId.equals(provider.profileScopeId())
                || !provider.isRegistrationCurrent()) throw new IllegalArgumentException("Resume owner unavailable");
        ProviderAvailabilityCheck check = (profile, candidate) -> profileId.equals(profile)
                && candidate == provider && profileId.equals(candidate.profileScopeId())
                && candidate.isRegistrationCurrent();
        DeferredProviderPlayback pending = new DeferredProviderPlayback(profileId, provider, "",
                target.media(null), target.previewEpisode(), saved.progressMs,
                Collections.emptyList(), Collections.emptyList(), check);
        pending.providers = Collections.unmodifiableList(new ArrayList<>(providers));
        pending.resumeTarget = target;
        return createPendingPlaybackIntent(context, new PendingPlayback(null, pending, null,
                null, SystemClock.elapsedRealtime()));
    }

    /** Opens Orbit Player immediately, then resolves a title trailer in the player. */
    public static Intent createDeferredTrailerPlaybackIntent(Context context, String profileId,
            MediaProvider provider, com.auras.orbit.providers.MediaItem seed,
            String loadedImdbId,
            com.auras.orbit.metadata.store.OrbitMetadataUserDecisions.TmdbLink expectedDecision,
            PlaybackRequest.MediaMetadata media,
            ProviderAvailabilityCheck availabilityCheck) {
        if (context == null || provider == null || provider.descriptor() == null
                || seed == null || media == null || availabilityCheck == null
                || profileId == null || profileId.trim().isEmpty()) {
            throw new IllegalArgumentException("A trailer playback request is incomplete.");
        }
        DeferredTrailerPlayback deferred = new DeferredTrailerPlayback(profileId,
                provider.descriptor().id, provider, seed, loadedImdbId, expectedDecision,
                media, availabilityCheck);
        return createPendingPlaybackIntent(context, new PendingPlayback(null, null, deferred,
                null, SystemClock.elapsedRealtime()));
    }

    /** Captures the phone shell's orientation so it can restore its window after player exit. */
    private static synchronized void rememberShellReturnOrientation(int orientation) {
        if (orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            pendingShellReturnOrientation = orientation;
        }
    }

    /** Consumed once by the shell when it resumes from this player. */
    public static synchronized int consumeShellReturnOrientation() {
        int orientation = pendingShellReturnOrientation;
        pendingShellReturnOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        return orientation;
    }

    private static Intent createPendingPlaybackIntent(Context context, PendingPlayback pending) {
        String key = UUID.randomUUID().toString();
        synchronized (PENDING_REQUESTS) {
            long now = SystemClock.elapsedRealtime();
            for (Map.Entry<String, PendingPlayback> entry : PENDING_REQUESTS.entrySet()) {
                PendingPlayback stale = entry.getValue();
                if (PlaybackHandoffExpiry.isExpired(stale.createdAtMs, now, REQUEST_TTL_MS)
                        && PENDING_REQUESTS.remove(entry.getKey(), stale)) {
                    stale.close();
                }
            }
            if (PENDING_REQUESTS.size() >= MAX_PENDING_REQUESTS) {
                throw new IllegalStateException("Too many playback requests are waiting to open.");
            }
            PENDING_REQUESTS.put(key, pending);
        }
        return new Intent(context, OrbitPlayerActivity.class)
                .putExtra(PlaybackRequest.EXTRA_REQUEST_KEY, key);
    }

    /** Consumes the in-memory request exactly once. */
    static PlaybackRequest consumePlaybackRequest(String key) {
        PendingPlayback pending = consumePendingPlayback(key);
        return pending == null ? null : pending.request;
    }

    private static PendingPlayback consumePendingPlayback(String key) {
        PendingPlayback pending = key == null ? null : PENDING_REQUESTS.remove(key);
        if (pending == null) return null;
        if (PlaybackHandoffExpiry.isExpired(pending.createdAtMs,
                SystemClock.elapsedRealtime(), REQUEST_TTL_MS)) {
            pending.close();
            return null;
        }
        return pending;
    }

    private static final class PendingPlayback {
        final PlaybackRequest request;
        final DeferredProviderPlayback deferredProviderPlayback;
        final DeferredTrailerPlayback deferredTrailerPlayback;
        final MediaProvider playbackProviderRegistration;
        final long createdAtMs;
        PendingPlayback(PlaybackRequest request, DeferredProviderPlayback deferredProviderPlayback,
                DeferredTrailerPlayback deferredTrailerPlayback,
                MediaProvider playbackProviderRegistration, long createdAtMs) {
            this.request = request;
            this.deferredProviderPlayback = deferredProviderPlayback;
            this.deferredTrailerPlayback = deferredTrailerPlayback;
            this.playbackProviderRegistration = playbackProviderRegistration;
            this.createdAtMs = createdAtMs;
        }
        void close() {
            if (request != null) {
                unregisterPlaybackObserver(request.observerKey);
                request.closeProviderHooks();
            }
        }
    }

    public static final class PipActionReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            final OrbitPlayerActivity activity;
            synchronized (PIP_ACTIVITY_LOCK) {
                activity = activePipActivity.get();
            }
            if (activity == null) return;
            String action = intent.getAction();
            activity.runOnUiThread(() -> activity.handlePipAction(action));
        }
    }

    public static boolean isPictureInPictureAvailable(Context context) {
        return context != null && context.getPackageManager().hasSystemFeature(
                        PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    public static boolean isAutomaticPictureInPictureEnabled(Context context) {
        return context != null && context.getSharedPreferences(PLAYER_PREFERENCES,
                Context.MODE_PRIVATE).getBoolean(AUTO_PIP_PREFERENCE, true);
    }

    public static void setAutomaticPictureInPictureEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getSharedPreferences(PLAYER_PREFERENCES, Context.MODE_PRIVATE)
                .edit().putBoolean(AUTO_PIP_PREFERENCE, enabled).apply();
    }

    private boolean isPipAvailableForThisPlayer() {
        return !television && isPictureInPictureAvailable(this);
    }

    private boolean isActuallyInPictureInPicture() {
        return pictureInPictureMode || isInPictureInPictureMode();
    }

    private void updatePictureInPictureParams() {
        if (!isPipAvailableForThisPlayer()) return;
        boolean autoEnter = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && activityResumed && player != null && player.isPlaying()
                && isAutomaticPictureInPictureEnabled(this);
        try {
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9))
                    .setActions(pictureInPictureActions());
            Rect sourceBounds = new Rect();
            if (playerView != null && playerView.getGlobalVisibleRect(sourceBounds)
                    && !sourceBounds.isEmpty()) {
                builder.setSourceRectHint(sourceBounds);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Api31PictureInPicture.setAutoEnterEnabled(builder, autoEnter);
            }
            setPictureInPictureParams(builder.build());
        } catch (RuntimeException unsupportedConfiguration) {
            // PiP is optional; normal playback remains available on unsupported launchers.
        }
    }

    private List<RemoteAction> pictureInPictureActions() {
        ArrayList<RemoteAction> actions = new ArrayList<>(4);
        boolean playing = player != null && player.isPlaying();
        actions.add(createPictureInPictureAction(
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Play", ACTION_PIP_TOGGLE, PIP_REQUEST_TOGGLE));
        actions.add(createPictureInPictureAction(android.R.drawable.ic_media_rew,
                "Back 10 seconds", ACTION_PIP_REWIND, PIP_REQUEST_REWIND));
        actions.add(createPictureInPictureAction(android.R.drawable.ic_media_ff,
                "Forward 10 seconds", ACTION_PIP_FORWARD, PIP_REQUEST_FORWARD));
        int maximumActions = 3;
        try { maximumActions = getMaxNumPictureInPictureActions(); }
        catch (RuntimeException unsupportedQuery) { /* Keep the three core actions only. */ }
        // Play/pause and both seek actions occupy the first three slots. Next is added only when
        // the device exposes another slot and the current request actually has a queued episode.
        // Orbit's queue contains following episodes only, so a previous-episode action is absent.
        if (request != null && !request.queue.isEmpty() && maximumActions > actions.size()) {
            actions.add(createPictureInPictureAction(android.R.drawable.ic_media_next,
                    "Next episode", ACTION_PIP_NEXT, PIP_REQUEST_NEXT));
        }
        return actions;
    }

    private RemoteAction createPictureInPictureAction(int iconResource, String title,
            String action, int requestCode) {
        Intent intent = new Intent(this, PipActionReceiver.class).setAction(action);
        int pendingIntentFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        pendingIntentFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                this, requestCode, intent, pendingIntentFlags);
        return new RemoteAction(Icon.createWithResource(this, iconResource), title, title,
                pendingIntent);
    }

    private void enterPictureInPictureFromControl() {
        if (!isPipAvailableForThisPlayer()) return;
        updatePictureInPictureParams();
        try {
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9))
                    .setActions(pictureInPictureActions());
            Rect sourceBounds = new Rect();
            if (playerView != null && playerView.getGlobalVisibleRect(sourceBounds)
                    && !sourceBounds.isEmpty()) builder.setSourceRectHint(sourceBounds);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Api31PictureInPicture.setAutoEnterEnabled(builder, false);
            }
            if (!enterPictureInPictureMode(builder.build())) {
                showStatus("Picture-in-picture could not start on this device.");
                main.postDelayed(this::hideStatus, 2200L);
            }
        } catch (RuntimeException unavailable) {
            showStatus("Picture-in-picture could not start on this device.");
            main.postDelayed(this::hideStatus, 2200L);
        }
    }

    private void handlePipAction(String action) {
        if (action == null || television || isFinishing() || isDestroyed()
                || player == null || !isActuallyInPictureInPicture()) return;
        if (ACTION_PIP_TOGGLE.equals(action)) {
            if (player.isPlaying()) player.pause(); else player.play();
        } else if (ACTION_PIP_REWIND.equals(action)) {
            seekBy(-10_000L);
        } else if (ACTION_PIP_FORWARD.equals(action)) {
            seekBy(10_000L);
        } else if (ACTION_PIP_NEXT.equals(action) && request != null && !request.queue.isEmpty()) {
            advanceToNextEpisodeFromControl();
        }
        updatePictureInPictureParams();
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private static final class Api31PictureInPicture {
        static void setAutoEnterEnabled(PictureInPictureParams.Builder builder, boolean enabled) {
            builder.setAutoEnterEnabled(enabled);
        }
    }

    /** Bounded artwork chosen by the current Details screen, kept only in the pending handoff. */
    public static final class DiscoveryArtwork {
        final String posterUrl, backdropUrl;
        final Bitmap backdrop;
        public DiscoveryArtwork(String posterUrl, String backdropUrl, Bitmap backdrop) {
            this.posterUrl = PlaybackRequest.isSafeProviderArtworkFallbackUrl(posterUrl) ? posterUrl : "";
            this.backdropUrl = PlaybackRequest.isSafeProviderArtworkFallbackUrl(backdropUrl) ? backdropUrl : "";
            this.backdrop = backdrop != null && !backdrop.isRecycled()
                    && backdrop.getWidth() <= 1920 && backdrop.getHeight() <= 1080
                    && backdrop.getAllocationByteCount() <= 8 * 1024 * 1024 ? backdrop : null;
        }
    }

    private static final class DeferredProviderPlayback {
        final String profileId;
        final MediaProvider provider;
        final String providerItemId;
        final PlaybackRequest.MediaMetadata media;
        final PlaybackRequest.EpisodeMetadata episode;
        final long initialPositionMs;
        final List<PlaybackRequest.QueueItem> queue;
        final List<PlaybackRequest.EpisodeCatalogueItem> episodeCatalogue;
        final ProviderAvailabilityCheck availabilityCheck;
        List<MediaProvider> providers = Collections.emptyList();
        com.auras.orbit.providers.MediaItem details;
        DiscoveryArtwork discoveryArtwork;
        ContinueResumeTarget resumeTarget;
        DeferredProviderPlayback(String profileId, MediaProvider provider, String providerItemId,
                PlaybackRequest.MediaMetadata media, PlaybackRequest.EpisodeMetadata episode,
                long initialPositionMs, List<PlaybackRequest.QueueItem> queue,
                List<PlaybackRequest.EpisodeCatalogueItem> episodeCatalogue,
                ProviderAvailabilityCheck availabilityCheck) {
            this.profileId = profileId;
            this.provider = provider;
            this.providerItemId = providerItemId;
            this.media = media;
            this.episode = episode == null ? PlaybackRequest.EpisodeMetadata.EMPTY : episode;
            this.initialPositionMs = Math.max(0L, initialPositionMs);
            this.queue = immutableDeferredQueue(queue, media);
            this.episodeCatalogue = PlaybackRequest.boundedEpisodeCatalogue(
                    episodeCatalogue, media, this.queue);
            this.availabilityCheck = availabilityCheck;
        }
    }

    private static final class DeferredTrailerPlayback {
        final String profileId;
        final String providerId;
        final MediaProvider provider;
        final com.auras.orbit.providers.MediaItem seed;
        final String loadedImdbId;
        final com.auras.orbit.metadata.store.OrbitMetadataUserDecisions.TmdbLink expectedDecision;
        final PlaybackRequest.MediaMetadata media;
        final ProviderAvailabilityCheck availabilityCheck;

        DeferredTrailerPlayback(String profileId, String providerId, MediaProvider provider,
                com.auras.orbit.providers.MediaItem seed, String loadedImdbId,
                com.auras.orbit.metadata.store.OrbitMetadataUserDecisions.TmdbLink expectedDecision,
                PlaybackRequest.MediaMetadata media,
                ProviderAvailabilityCheck availabilityCheck) {
            this.profileId = profileId;
            this.providerId = providerId;
            this.provider = provider;
            this.seed = seed;
            this.loadedImdbId = loadedImdbId == null ? "" : loadedImdbId;
            this.expectedDecision = expectedDecision;
            this.media = media;
            this.availabilityCheck = availabilityCheck;
        }
    }

    private static final class DeferredTrailerCompletion {
        final int generation;
        final DeferredTrailerPlayback playback;
        final List<com.auras.orbit.metadata.TmdbTrailerVideo> videos;
        final String errorStatus;

        DeferredTrailerCompletion(int generation, DeferredTrailerPlayback playback,
                List<com.auras.orbit.metadata.TmdbTrailerVideo> videos, String errorStatus) {
            this.generation = generation;
            this.playback = playback;
            this.videos = videos;
            this.errorStatus = errorStatus;
        }
    }

    private static List<PlaybackRequest.QueueItem> immutableDeferredQueue(
            List<PlaybackRequest.QueueItem> queue, PlaybackRequest.MediaMetadata sharedMedia) {
        if (queue == null || queue.isEmpty()) return Collections.emptyList();
        if (queue.size() > PlaybackRequest.MAX_QUEUE_ITEMS) {
            throw new IllegalArgumentException("The episode queue is too large.");
        }
        ArrayList<PlaybackRequest.QueueItem> copy = new ArrayList<>(queue.size());
        long serializedBytes = 0L;
        for (PlaybackRequest.QueueItem item : queue) {
            if (item == null) throw new IllegalArgumentException("The episode queue contains an empty entry.");
            serializedBytes += item.serializedSizeBytes(sharedMedia);
            if (serializedBytes > PlaybackRequest.MAX_QUEUE_SERIALIZED_BYTES) {
                throw new IllegalArgumentException("Episode queue metadata is too large.");
            }
            copy.add(item);
        }
        return Collections.unmodifiableList(copy);
    }

    private static final class QueuedEpisodeResolution {
        final int generation;
        final PlaybackRequest.QueueItem item;
        final String profileId;
        final MediaProvider provider;
        final String pluginId;
        final boolean fromEpisodeCatalogue;
        final boolean completeCurrentOnSuccess;
        final boolean saveAtDuration;
        final boolean playWhenReadyOnSuccess;
        boolean playbackStarted;
        boolean fromCache;

        QueuedEpisodeResolution(int generation, PlaybackRequest.QueueItem item, String profileId,
                MediaProvider provider, boolean fromEpisodeCatalogue,
                boolean completeCurrentOnSuccess, boolean saveAtDuration,
                boolean playWhenReadyOnSuccess) {
            this.generation = generation;
            this.item = item;
            this.profileId = profileId;
            this.provider = provider;
            this.pluginId = provider.owningPluginId();
            this.fromEpisodeCatalogue = fromEpisodeCatalogue;
            this.completeCurrentOnSuccess = completeCurrentOnSuccess;
            this.saveAtDuration = saveAtDuration;
            this.playWhenReadyOnSuccess = playWhenReadyOnSuccess;
        }
    }

    /** A weak shell-side guard for provider removal and episode/profile changes during lookup. */
    public interface ProviderAvailabilityCheck {
        boolean isAvailable(String profileId, MediaProvider provider);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try (OrbitStartupDiagnostics.Section playerInitialization =
                     OrbitStartupDiagnostics.beginSection(
                             OrbitStartupDiagnostics.SectionStage.PLAYER_ACTIVITY_INITIALIZATION)) {
            registerApi33BackCallback();
            String requestKey = getIntent() == null ? null
                    : getIntent().getStringExtra(PlaybackRequest.EXTRA_REQUEST_KEY);
            PendingPlayback pending = consumePendingPlayback(requestKey);
            request = pending == null ? null : pending.request;
            deferredProviderPlayback = pending == null ? null : pending.deferredProviderPlayback;
            deferredTrailerPlayback = pending == null ? null : pending.deferredTrailerPlayback;
            playbackProviderRegistration = pending == null ? null
                    : pending.playbackProviderRegistration != null
                            ? pending.playbackProviderRegistration
                            : pending.deferredProviderPlayback == null
                                    ? null : pending.deferredProviderPlayback.provider;
            releaseUnreferencedSubtitleDocumentGrants();
            television = isTelevisionDevice();
            if (!television) {
                int initialOrientation = getResources().getConfiguration().orientation;
                returnOrientation = initialOrientation == Configuration.ORIENTATION_LANDSCAPE
                        ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
                rememberShellReturnOrientation(returnOrientation);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }
            hideSystemChrome();
            if (request == null && deferredProviderPlayback == null && deferredTrailerPlayback == null) {
                showInvalidRequest();
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_ACTIVITY_READY);
                return;
            }
            if (!television && isPictureInPictureAvailable(this)) {
                synchronized (PIP_ACTIVITY_LOCK) {
                    activePipActivity = new WeakReference<>(this);
                }
            }
            android.app.Application application = getApplication();
            libraryStore = application instanceof OrbitApplication
                    ? ((OrbitApplication) application).getLocalLibraryStore()
                    : new LocalLibraryStore(this);
            if (deferredProviderPlayback != null) {
                showProviderResolutionState("Finding links…", true);
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_ACTIVITY_READY);
                if (deferredProviderPlayback.resumeTarget != null) {
                    startContinueResumeAfterDraw(deferredProviderPlayback);
                } else startDeferredProviderResolution();
                return;
            }
            if (deferredTrailerPlayback != null) {
                showProviderResolutionState("Finding trailer…", true);
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_ACTIVITY_READY);
                startDeferredTrailerResolution();
                return;
            }
            currentSource = request.getDefaultSource();
            buildPlayerSurface();
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_ACTIVITY_READY);
            buildPlayer();
            loadSource(currentSource, request.initialPositionMs, true);
            requestDiscoveredSkipSegments();
            if (!request.ephemeral) main.postDelayed(progressTask, PROGRESS_INTERVAL_MS);
        }
    }

    private void hideSystemChrome() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveSystemBars(getWindow());
    }

    private static void applyImmersiveSystemBars(Window window) {
        WindowCompat.enableEdgeToEdge(window);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyLegacyTransparentSystemBarColors(window);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && Api30WindowInsets.hideSystemBars(window)) return;
        applyLegacyImmersiveFlags(window);
    }

    /** API 21–34 need explicit transparent bar colors; API 35+ enforces edge-to-edge. */
    @SuppressWarnings("deprecation")
    private static void applyLegacyTransparentSystemBarColors(Window window) {
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
    }

    /** Legacy immersive flags remain the compatibility path on devices before API 30. */
    @SuppressWarnings("deprecation")
    private static void applyLegacyImmersiveFlags(Window window) {
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private static final class Api30WindowInsets {
        static boolean hideSystemBars(Window window) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) return false;
            controller.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
            return true;
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private static final class Api28WindowLayout {
        static void allowShortEdgeCutout(WindowManager.LayoutParams params) {
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
    }

    private void registerApi33BackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33BackHandling.register(this);
        }
    }

    private void unregisterApi33BackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33BackHandling.unregister(this);
        }
    }

    private void handleBackNavigation() {
        if (youtubeTrailerWebView != null) {
            finishPlayback(StopReason.USER_EXIT);
            return;
        }
        if (episodeDrawerPanel != null) {
            closeEpisodeDrawer();
            return;
        }
        finishPlayback(lastSourceFailed ? StopReason.FAILURE : StopReason.USER_EXIT);
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Api33BackHandling {
        static void register(OrbitPlayerActivity activity) {
            OnBackInvokedCallback callback = activity::handleBackNavigation;
            activity.api33BackCallback = callback;
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        }

        static void unregister(OrbitPlayerActivity activity) {
            Object callback = activity.api33BackCallback;
            if (callback instanceof OnBackInvokedCallback) {
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (OnBackInvokedCallback) callback);
                activity.api33BackCallback = null;
            }
        }
    }

    private void showInvalidRequest() {
        root = new FrameLayout(this);
        root.setBackgroundColor(SCREEN);
        LinearLayout message = new LinearLayout(this);
        message.setGravity(Gravity.CENTER);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView heading = text("Playback request unavailable", 22, TEXT, true);
        TextView detail = text("This playback link is invalid or no longer available.", 15, MUTED, false);
        Button back = button("Back", v -> finishPlayback(StopReason.USER_EXIT));
        message.addView(heading);
        message.addView(detail, marginParams(-2, -2, 0, 12, 0, 18));
        message.addView(back, new LinearLayout.LayoutParams(dp(180), dp(52)));
        root.addView(message, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        back.requestFocus();
    }

    private void showProviderResolutionState(String status, boolean loading) {
        DeferredProviderPlayback pending = deferredProviderPlayback;
        DeferredTrailerPlayback trailer = deferredTrailerPlayback;
        clearTvLinkDiscovery();
        if (television && pending != null) {
            showTvLinkDiscovery(pending, status, loading);
            return;
        }
        if (!television && pending != null) {
            showPhoneLinkDiscovery(pending, status, loading);
            return;
        }
        root = new FrameLayout(this);
        root.setBackgroundColor(SCREEN);
        LinearLayout message = new LinearLayout(this);
        message.setGravity(Gravity.CENTER);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setPadding(dp(24), dp(24), dp(24), dp(24));
        String title = pending != null ? pending.media.title
                : trailer != null ? trailer.media.title : "Provider playback";
        message.addView(text(title, 22, TEXT, true));
        String episodeTitle = pending == null ? "" : pending.episode.title;
        if (episodeTitle != null && !episodeTitle.trim().isEmpty()) {
            message.addView(text(episodeTitle, 15, MUTED, false),
                    marginParams(-2, -2, 0, 8, 0, 0));
        }
        if (loading) {
            ProgressBar progress = new ProgressBar(this);
            message.addView(progress, marginParams(dp(42), dp(42), 0, 20, 0, 18));
        }
        TextView detail = text(status, 15, MUTED, false);
        detail.setGravity(Gravity.CENTER);
        message.addView(detail, marginParams(-2, -2, 0, loading ? 0 : 18, 0, 0));
        skipLinkLoadingButton = null;
        if (pending != null) {
            if (loading) {
                skipLinkLoadingButton = button("Skip Loading (0)", v -> skipInitialLinkDiscovery());
                skipLinkLoadingButton.setTag("player_skip_link_loading");
                skipLinkLoadingButton.setEnabled(false);
                message.addView(skipLinkLoadingButton, marginParams(dp(230), dp(52), 0, 18, 0, 0));
            } else {
                Button retry = button("Retry", v -> {
                    if (!isDeferredProviderContextCurrent()) return;
                    showProviderResolutionState("Finding links…", true);
                    startDeferredProviderResolution();
                });
                message.addView(retry, marginParams(dp(180), dp(52), 0, 18, 0, 0));
            }
        }
        Button back = button("Back", v -> finishPlayback(StopReason.USER_EXIT));
        message.addView(back, marginParams(dp(180), dp(52), 0, 22, 0, 0));
        root.addView(message, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        back.requestFocus();
    }

    private void showTvLinkDiscovery(DeferredProviderPlayback pending, String status, boolean loading) {
        TvLinkDiscoveryView screen = new TvLinkDiscoveryView(this, pending.media, pending.episode,
                pending.details != null || pending.resumeTarget != null ? "Providers" : pending.provider.descriptor().name, status, loading, () -> {
                    if (loading) skipInitialLinkDiscovery();
                    else if (isDeferredProviderContextCurrent()) {
                        showProviderResolutionState("Finding links…", true);
                        startDeferredProviderResolution();
                    }
                }, () -> finishPlayback(StopReason.USER_EXIT));
        tvLinkDiscoveryView = screen;
        skipLinkLoadingButton = loading ? screen.primary : null;
        root = screen;
        setContentView(root);
        (loading ? screen.back : screen.primary).requestFocus();
        if (isDeferredProviderContextCurrent()) loadTvLinkDiscoveryArtwork(pending, screen);
    }

    private void showPhoneLinkDiscovery(DeferredProviderPlayback pending, String status, boolean loading) {
        PhoneLinkDiscoveryView screen = new PhoneLinkDiscoveryView(this, pending.media, pending.episode,
                pending.details != null || pending.resumeTarget != null ? "Providers" : pending.provider.descriptor().name, status, loading, () -> {
                    if (loading) skipInitialLinkDiscovery();
                    else if (isDeferredProviderContextCurrent()) {
                        showProviderResolutionState("Finding links…", true);
                        startDeferredProviderResolution();
                    }
                }, () -> finishPlayback(StopReason.USER_EXIT));
        phoneLinkDiscoveryView = screen;
        skipLinkLoadingButton = loading ? screen.primary : null;
        root = screen;
        setContentView(root);
        if (isDeferredProviderContextCurrent()) loadPhoneLinkDiscoveryArtwork(pending, screen);
    }

    /** Phone and TV share exactly the same artwork lookup and fallback policy. */
    private void loadPhoneLinkDiscoveryArtwork(DeferredProviderPlayback pending, PhoneLinkDiscoveryView screen) {
        loadDiscoveryArtwork(pending, screen, screen.poster, screen.backdrop);
    }

    private void clearTvLinkDiscovery() {
        if (tvLinkArtworkLoad != null) tvLinkArtworkLoad.cancel();
        if (tvLinkBackdropLoad != null) tvLinkBackdropLoad.cancel();
        tvLinkArtworkLoad = null;
        tvLinkBackdropLoad = null;
        tvLinkDiscoveryView = null;
        phoneLinkDiscoveryView = null;
    }

    /** Artwork is optional; it never delays, restarts or participates in link discovery. */
    private void loadTvLinkDiscoveryArtwork(DeferredProviderPlayback pending, TvLinkDiscoveryView screen) {
        loadDiscoveryArtwork(pending, screen, screen.poster, screen.backdrop);
    }

    private void loadDiscoveryArtwork(DeferredProviderPlayback pending, View screen,
            ImageView posterView, ImageView backdropView) {
        final EpisodeArtworkLoad posterLoad = new EpisodeArtworkLoad();
        final EpisodeArtworkLoad backdropLoad = new EpisodeArtworkLoad();
        tvLinkArtworkLoad = posterLoad;
        tvLinkBackdropLoad = backdropLoad;
        final DiscoveryArtwork artwork = pending.discoveryArtwork;
        // UI-thread-only result state. Each successful image is displayed immediately;
        // the other image is a fallback only after its own lookup has failed.
        final Bitmap[] images = new Bitmap[2];
        final boolean[] done = new boolean[2];
        java.util.function.BiConsumer<Integer, Bitmap> publish = (index, bitmap) -> {
            if (tvLinkArtworkLoad != posterLoad || tvLinkBackdropLoad != backdropLoad
                    || deferredProviderPlayback != pending || root != screen
                    || isFinishing() || isDestroyed() || !isDeferredProviderContextCurrent()) return;
            images[index] = bitmap;
            done[index] = true;
            if (bitmap != null) (index == 0 ? posterView : backdropView).setImageBitmap(bitmap);
            if (done[0] && done[1]) {
                if (images[0] == null && images[1] != null) posterView.setImageBitmap(images[1]);
                if (images[1] == null && images[0] != null) backdropView.setImageBitmap(images[0]);
            }
        };
        String preferredPoster = artwork == null ? "" : artwork.posterUrl;
        String preferredBackdrop = artwork == null ? "" : artwork.backdropUrl;
        String providerPoster = pending.details == null ? "" : pending.details.posterUrl;
        if (artwork != null && artwork.backdrop != null && !artwork.backdrop.isRecycled()
                && !preferredPoster.isEmpty() && preferredPoster.equals(preferredBackdrop)) {
            publish.accept(0, artwork.backdrop);
            publish.accept(1, artwork.backdrop);
            return;
        }
        startDiscoveryArtworkTask(posterLoad, 0, () -> {
            if (!TextUtils.isEmpty(preferredPoster)) {
                Bitmap selected = tvDiscoveryArtwork(pending, preferredPoster, "",
                        ArtworkRepository.Role.POSTER, posterLoad);
                if (selected != null || preferredPoster.equals(providerPoster)) return selected;
            }
            return tvDiscoveryArtwork(pending, pending.media.posterUri, providerPoster,
                    ArtworkRepository.Role.POSTER, posterLoad);
        }, publish);
        if (artwork != null && artwork.backdrop != null && !artwork.backdrop.isRecycled()) {
            publish.accept(1, artwork.backdrop);
        } else {
            startDiscoveryArtworkTask(backdropLoad, 1, () -> {
                if (!TextUtils.isEmpty(preferredBackdrop)) {
                    Bitmap selected = tvDiscoveryArtwork(pending, preferredBackdrop, "",
                            ArtworkRepository.Role.BACKDROP, backdropLoad);
                    if (selected != null || preferredBackdrop.equals(pending.media.providerFallbackArtworkUrl))
                        return selected;
                }
                return tvDiscoveryArtwork(pending, pending.media.resumeArtworkRef,
                        pending.media.providerFallbackArtworkUrl, ArtworkRepository.Role.BACKDROP, backdropLoad);
            }, publish);
        }
    }

    private void startDiscoveryArtworkTask(EpisodeArtworkLoad load, int index,
            java.util.concurrent.Callable<Bitmap> action,
            java.util.function.BiConsumer<Integer, Bitmap> publish) {
        try {
            load.setFuture(LOGO_EXECUTOR.submit(() -> {
                Bitmap result = null;
                try { if (!load.isCancelled()) result = action.call(); }
                catch (Exception unavailable) { /* Optional artwork. */ }
                final Bitmap ready = result;
                if (!load.isCancelled()) main.post(() -> {
                    if (!load.isCancelled()) publish.accept(index, ready);
                });
            }));
        } catch (RuntimeException busy) {
            load.cancel();
            publish.accept(index, null);
        }
    }

    private Bitmap tvDiscoveryArtwork(DeferredProviderPlayback pending, String reference,
            String fallback, ArtworkRepository.Role role, EpisodeArtworkLoad load) {
        if (load.isCancelled()) return null;
        if (ArtworkRepository.isLibraryReferenceForProfile(pending.profileId, reference)) {
            Bitmap cached = decodeTvDiscoveryFile(
                    ArtworkRepository.retainedFile(getApplicationContext(), reference));
            if (cached != null) return cached;
        }
        String url = PlaybackRequest.isSafeProviderArtworkFallbackUrl(reference)
                ? reference : fallback;
        if (!PlaybackRequest.isSafeProviderArtworkFallbackUrl(url) || load.isCancelled()) return null;
        try {
            // Retained and source-cache artwork already uses the shell's authenticated
            // pipeline. A fallback URL alone does not establish a credential origin.
            ArtworkRepository.Candidate candidate = ArtworkRepository.Candidate.provider(role,
                    pending.media.providerId, url, "", Collections.emptyMap());
            String sourceReference = ArtworkRepository.sourceReference(pending.profileId, candidate);
            String retainedReference = ArtworkRepository.libraryReference(pending.profileId, candidate);
            Bitmap cached = decodeTvDiscoveryFile(ArtworkRepository.retainedFile(
                    getApplicationContext(), retainedReference));
            if (cached != null || load.isCancelled()) return cached;
            cached = decodeTvDiscoveryFile(ArtworkRepository.sourceCacheFile(
                    getApplicationContext(), sourceReference));
            if (cached != null || load.isCancelled()) return cached;
            byte[] bytes = ArtworkRepository.fetch(candidate, MAX_EPISODE_STILL_LOAD_MS,
                    new ArtworkRepository.FetchObserver() {
                        @Override public boolean isCancelled() { return load.isCancelled(); }
                        @Override public void onConnectionOpened(HttpURLConnection connection) {
                            load.attachConnection(connection);
                        }
                        @Override public void onConnectionClosed(HttpURLConnection connection) {
                            load.clearConnection(connection);
                        }
                    });
            if (bytes == null || bytes.length > MAX_EPISODE_STILL_BYTES || load.isCancelled()) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            BitmapFactory.Options options = tvDiscoveryDecodeOptions(bounds);
            return options == null ? null : BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (RuntimeException invalidArtwork) {
            return null;
        }
    }

    private static Bitmap decodeTvDiscoveryFile(File file) {
        if (file == null || !file.isFile() || file.length() <= 0L
                || file.length() > MAX_EPISODE_STILL_BYTES) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            BitmapFactory.Options options = tvDiscoveryDecodeOptions(bounds);
            return options == null ? null : BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        } catch (RuntimeException invalidArtwork) {
            return null;
        }
    }

    private static BitmapFactory.Options tvDiscoveryDecodeOptions(BitmapFactory.Options bounds) {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / options.inSampleSize > 1280
                || bounds.outHeight / options.inSampleSize > 720) options.inSampleSize *= 2;
        return options;
    }

    private void startDeferredTrailerResolution() {
        final DeferredTrailerPlayback pending = deferredTrailerPlayback;
        final int generation = ++trailerResolutionGeneration;
        if (pending == null || !(getApplication() instanceof OrbitApplication)) {
            if (pending == null) {
                showProviderResolutionState("Orbit could not start this trailer lookup.", false);
            } else {
                showDeferredTrailerResolutionError(generation, pending,
                        "Orbit could not start this trailer lookup.");
            }
            return;
        }
        if (!isDeferredTrailerContextCurrent(pending)) {
            showDeferredTrailerResolutionError(generation, pending,
                    "The active profile or provider changed. Return to Details and try again.");
            return;
        }
        final OrbitApplication application = (OrbitApplication) getApplication();
        try {
            trailerResolutionTask = application.loadProviderTrailerVideos(
                    pending.profileId, pending.providerId, pending.seed, pending.loadedImdbId,
                    pending.expectedDecision, videos -> {
                        if (!isCurrentDeferredTrailerResolution(generation, pending)) return;
                        if (!isDeferredTrailerContextCurrent(pending)) {
                            showDeferredTrailerResolutionError(generation, pending,
                                    "The active profile or provider changed. Return to Details and try again.");
                            return;
                        }
                        if (videos == null || videos.isEmpty()) {
                            showDeferredTrailerResolutionError(generation, pending,
                                    "No playable trailer is available.");
                            return;
                        }
                        onDeferredTrailerVideosLoaded(generation, pending, videos);
                    });
        } catch (RuntimeException failure) {
            trailerResolutionTask = null;
            showDeferredTrailerResolutionError(generation, pending,
                    "Orbit could not start this trailer lookup.");
        }
    }

    private void onDeferredTrailerVideosLoaded(int generation, DeferredTrailerPlayback pending,
            List<com.auras.orbit.metadata.TmdbTrailerVideo> videos) {
        if (!isCurrentDeferredTrailerResolution(generation, pending)) return;
        if (!activityResumed) {
            deferredTrailerCompletion = new DeferredTrailerCompletion(generation, pending,
                    videos, null);
            return;
        }
        if (!isDeferredTrailerContextCurrent(pending)) {
            showDeferredTrailerResolutionError(generation, pending,
                    "The active profile or provider changed. Return to Details and try again.");
            return;
        }
        if (videos == null || videos.isEmpty()) {
            showDeferredTrailerResolutionError(generation, pending,
                    "No playable trailer is available.");
            return;
        }
        try {
            trailerResolutionTask = null;
            showYouTubeTrailerPlayer(videos);
            deferredTrailerPlayback = null;
            trailerResolutionGeneration++;
        } catch (RuntimeException failure) {
            showDeferredTrailerResolutionError(generation, pending,
                    "Orbit could not open this trailer.");
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void showYouTubeTrailerPlayer(List<com.auras.orbit.metadata.TmdbTrailerVideo> videos) {
        destroyYouTubeTrailerWebView();
        FrameLayout playerRoot = new FrameLayout(this);
        playerRoot.setBackgroundColor(SCREEN);

        WebView webView = new WebView(this);
        youtubeTrailerWebView = webView;
        youtubeTrailerRoot = playerRoot;
        root = playerRoot;
        webView.setBackgroundColor(SCREEN);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        // YouTube supplies focus indicators for its controls. Avoid a second
        // Android highlight around the entire video surface on TV.
        if (television) {
            webView.setDefaultFocusHighlightEnabled(false);
        }
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view,
                    WebResourceRequest request) {
                return request.isForMainFrame()
                        && !TmdbTrailerRepositoryKt.isAllowedYouTubeTrailerMainFrameNavigation(
                                request.getUrl().toString());
            }

            @Override @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !TmdbTrailerRepositoryKt.isAllowedYouTubeTrailerMainFrameNavigation(url);
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                    WebResourceError error) {
                if (request.isForMainFrame() && view == youtubeTrailerWebView) {
                    showYouTubeTrailerUnavailable();
                }
            }

            @Override public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                if (view == youtubeTrailerWebView) showYouTubeTrailerUnavailable();
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                FrameLayout container = youtubeTrailerRoot;
                if (view == null || container == null
                        || youtubeTrailerCustomView != null) {
                    if (callback != null) {
                        try { callback.onCustomViewHidden(); } catch (RuntimeException ignored) { }
                    }
                    return;
                }
                if (view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) view.getParent()).removeView(view);
                }
                youtubeTrailerCustomView = view;
                youtubeTrailerCustomViewCallback = callback;
                container.addView(view, new FrameLayout.LayoutParams(-1, -1));
                hideSystemChrome();
            }

            @Override public void onHideCustomView() {
                hideYouTubeTrailerCustomView();
            }

            @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                    boolean isUserGesture, android.os.Message resultMsg) {
                return false;
            }
        });
        Button initialTrailerFocus = null;
        if (television) {
            // Keep the remote in Orbit's controls, outside the YouTube surface.
            webView.setFocusableInTouchMode(false);
            webView.setFocusable(false);
            LinearLayout layout = new LinearLayout(this);
            layout.setOrientation(LinearLayout.VERTICAL);
            // TV playback is controlled exclusively by Orbit's remote-focusable buttons.
            // Keep pointer events out of the embedded player as well.
            FrameLayout videoSurface = new FrameLayout(this) {
                @Override public boolean dispatchTouchEvent(MotionEvent event) { return true; }
            };
            videoSurface.addView(webView, new FrameLayout.LayoutParams(-1, -1));
            layout.addView(videoSurface, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout controls = new LinearLayout(this);
            controls.setGravity(Gravity.CENTER);
            controls.setPadding(dp(12), dp(6), dp(12), dp(6));
            controls.setBackgroundColor(SCREEN);
            Button exit = addTrailerControl(controls, "Back", "exit");
            exit.setContentDescription("Back to title");
            Button back = addTrailerControl(controls, "Back 10s", "back");
            Button toggle = addTrailerControl(controls, "Play / Pause", "toggle");
            Button forward = addTrailerControl(controls, "Forward 10s", "forward");
            exit.setNextFocusRightId(back.getId());
            back.setNextFocusLeftId(exit.getId());
            toggle.setNextFocusLeftId(back.getId());
            back.setNextFocusRightId(toggle.getId());
            toggle.setNextFocusRightId(forward.getId());
            forward.setNextFocusLeftId(toggle.getId());
            layout.addView(controls, new LinearLayout.LayoutParams(-1, -2));
            playerRoot.addView(layout, new FrameLayout.LayoutParams(-1, -1));
            initialTrailerFocus = toggle;
        } else {
            playerRoot.addView(webView, new FrameLayout.LayoutParams(-1, -1));
        }
        setContentView(playerRoot);
        if (initialTrailerFocus != null) initialTrailerFocus.requestFocus();
        String trailerAppOrigin = "https://" + getPackageName() + "/";
        webView.loadDataWithBaseURL(trailerAppOrigin,
                TmdbTrailerRepositoryKt.createYouTubeTrailerEmbedHtml(videos, trailerAppOrigin, television),
                "text/html", "UTF-8", null);
        if (!television) webView.requestFocus();
    }

    private Button addTrailerControl(LinearLayout controls, String label, String action) {
        Button control = button(label, view -> {
            if ("exit".equals(action)) {
                handleBackNavigation();
                return;
            }
            WebView webView = youtubeTrailerWebView;
            if (webView != null) {
                webView.evaluateJavascript("if (typeof orbitTrailerAction === 'function') "
                        + "orbitTrailerAction('" + action + "')", null);
            }
        });
        // Match the compact title-page actions used on TV.
        control.setTextSize(12);
        control.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        control.setMinHeight(0);
        control.setMinimumHeight(0);
        control.setMinWidth(0);
        control.setMinimumWidth(0);
        control.setPadding(dp(13), 0, dp(13), 0);
        control.setBackgroundResource(R.drawable.orbit_focus_button);
        control.setTextColor(getColor(R.color.orbit_button_text));
        control.setOnFocusChangeListener((view, focused) -> {
            view.animate().scaleX(focused ? 1.045f : 1f)
                    .scaleY(focused ? 1.045f : 1f).setDuration(130).start();
        });
        control.setId(View.generateViewId());
        control.setDefaultFocusHighlightEnabled(false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(28));
        params.setMargins(dp(4), 0, dp(4), 0);
        controls.addView(control, params);
        return control;
    }

    private void showYouTubeTrailerUnavailable() {
        destroyYouTubeTrailerWebView();
        root = new FrameLayout(this);
        root.setBackgroundColor(SCREEN);
        LinearLayout message = new LinearLayout(this);
        message.setGravity(Gravity.CENTER);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView detail = text("This trailer is unavailable. Press Back to return.", 18, TEXT, false);
        detail.setGravity(Gravity.CENTER);
        message.addView(detail, marginParams(-2, -2, 0, 0, 0, 0));
        Button back = button("Back", v -> handleBackNavigation());
        back.setContentDescription("Back to title");
        message.addView(back, marginParams(dp(180), dp(52), 0, 18, 0, 0));
        root.addView(message, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        back.requestFocus();
    }

    private void hideYouTubeTrailerCustomView() {
        View customView = youtubeTrailerCustomView;
        WebChromeClient.CustomViewCallback callback = youtubeTrailerCustomViewCallback;
        youtubeTrailerCustomView = null;
        youtubeTrailerCustomViewCallback = null;
        if (customView != null && customView.getParent() instanceof ViewGroup) {
            ((ViewGroup) customView.getParent()).removeView(customView);
        }
        if (callback != null) {
            try { callback.onCustomViewHidden(); } catch (RuntimeException ignored) { }
        }
        WebView webView = youtubeTrailerWebView;
        if (webView != null && !television) webView.requestFocus();
        hideSystemChrome();
    }

    private void destroyYouTubeTrailerWebView() {
        hideYouTubeTrailerCustomView();
        WebView webView = youtubeTrailerWebView;
        youtubeTrailerWebView = null;
        youtubeTrailerRoot = null;
        if (webView == null) return;
        webView.setWebChromeClient(null);
        webView.setWebViewClient(null);
        try { webView.stopLoading(); } catch (RuntimeException ignored) { }
        try { webView.onPause(); } catch (RuntimeException ignored) { }
        if (webView.getParent() instanceof ViewGroup) {
            ((ViewGroup) webView.getParent()).removeView(webView);
        }
        try { webView.loadUrl("about:blank"); } catch (RuntimeException ignored) { }
        try { webView.removeAllViews(); } catch (RuntimeException ignored) { }
        try { webView.destroy(); } catch (RuntimeException ignored) { }
    }

    private void showDeferredTrailerResolutionError(int generation,
            DeferredTrailerPlayback pending, String message) {
        if (!isCurrentDeferredTrailerResolution(generation, pending)) return;
        if (!activityResumed) {
            deferredTrailerCompletion = new DeferredTrailerCompletion(generation, pending,
                    null, message);
            return;
        }
        deferredTrailerCompletion = null;
        String status = isDeferredTrailerContextCurrent(pending)
                ? message
                : "The active profile or provider changed. Return to Details and try again.";
        showProviderResolutionState(status, false);
    }

    private void resumeDeferredTrailerCompletion() {
        DeferredTrailerCompletion completion = deferredTrailerCompletion;
        deferredTrailerCompletion = null;
        if (completion == null
                || !isCurrentDeferredTrailerResolution(completion.generation,
                        completion.playback)) return;
        if (completion.errorStatus != null) {
            showDeferredTrailerResolutionError(completion.generation, completion.playback,
                    completion.errorStatus);
        } else {
            onDeferredTrailerVideosLoaded(completion.generation, completion.playback,
                    completion.videos);
        }
    }

    private boolean isCurrentDeferredTrailerResolution(int generation,
            DeferredTrailerPlayback pending) {
        return generation == trailerResolutionGeneration
                && deferredTrailerPlayback == pending && !isFinishing() && !isDestroyed();
    }

    private boolean isDeferredTrailerContextCurrent(DeferredTrailerPlayback pending) {
        if (pending == null || isFinishing() || isDestroyed()
                || !(getApplication() instanceof OrbitApplication)
                || pending.provider == null || pending.provider.descriptor() == null
                || !TextUtils.equals(pending.providerId, pending.provider.descriptor().id)) {
            return false;
        }
        OrbitApplication application = (OrbitApplication) getApplication();
        com.auras.orbit.profile.LocalProfileStore.Profile active =
                application.getLocalProfileStore().getActiveProfile();
        if (active == null || !TextUtils.equals(active.id, pending.profileId)) return false;
        try {
            return pending.availabilityCheck.isAvailable(pending.profileId, pending.provider);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void cancelDeferredTrailerResolution() {
        deferredTrailerCompletion = null;
        if (deferredTrailerPlayback == null) return;
        trailerResolutionGeneration++;
        if (trailerResolutionTask != null) trailerResolutionTask.cancel(true);
        trailerResolutionTask = null;
        if (getApplication() instanceof OrbitApplication) {
            ((OrbitApplication) getApplication()).cancelTmdbTrailerNetwork();
        }
        deferredTrailerPlayback = null;
    }

    private void startContinueResumeAfterDraw(DeferredProviderPlayback pending) {
        View screen = root;
        android.view.ViewTreeObserver observer = screen.getViewTreeObserver();
        observer.addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
            private boolean posted;
            @Override public void onDraw() {
                if (posted) return;
                posted = true;
                screen.post(() -> {
                    android.view.ViewTreeObserver current = screen.getViewTreeObserver();
                    if (current.isAlive()) current.removeOnDrawListener(this);
                    if (deferredProviderPlayback != pending || root != screen || isFinishing() || isDestroyed()) return;
                    OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_SCREEN_DRAWN);
                    startDeferredProviderResolution();
                });
            }
        });
    }

    private boolean currentContinueResume(DeferredProviderPlayback pending, int generation, int step) {
        return pending == deferredProviderPlayback && generation == providerResolutionGeneration
                && step == continueResumeStep && !isFinishing() && !isDestroyed();
    }

    private boolean currentResumeProgress(DeferredProviderPlayback pending) {
        if (pending == null) return false;
        if (pending.resumeTarget == null) return true;
        try {
            return libraryStore != null && pending.resumeTarget.matches(libraryStore.getContinueWatchingTitle(
                    pending.profileId, pending.resumeTarget.saved.stableId));
        } catch (RuntimeException unavailable) {
            // If the saved identity cannot be read, do not resume from an obsolete snapshot.
            return false;
        }
    }

    private void cancelContinueResumeWork() {
        continueResumeStep++;
        if (continueResumeBatch != null) continueResumeBatch.close();
        continueResumeBatch = null;
        java.util.concurrent.Future<?> preparation = continueResumePreparation;
        continueResumePreparation = null;
        if (preparation != null) {
            preparation.cancel(true);
            if (preparation instanceof Runnable) RESUME_PREPARATION.remove((Runnable) preparation);
        }
    }

    private void failContinueResume(DeferredProviderPlayback pending, String message) {
        if (deferredProviderPlayback != pending || isFinishing() || isDestroyed()) return;
        cancelContinueResumeWork();
        showProviderResolutionState(message + " Your saved progress is unchanged. Press Back or retry.", false);
    }

    private void startContinueResumeResolution(DeferredProviderPlayback pending) {
        cancelContinueResumeWork();
        if (!isDeferredProviderContextCurrent() || !currentResumeProgress(pending)) {
            failContinueResume(pending, "The saved playback or provider changed.");
            return;
        }
        providerOperationCoordinator = ((OrbitApplication) getApplication()).getProviderOperationCoordinator();
        if (providerOperationCoordinator == null) {
            failContinueResume(pending, "Provider resolution is unavailable.");
            return;
        }
        int generation = ++providerResolutionGeneration;
        ContinueResumeTarget target = pending.resumeTarget;
        try {
            com.auras.orbit.providers.MediaItem cached = target.cache == null ? null
                    : target.cache.get(pending.provider, pending.profileId, target.seed, SystemClock.elapsedRealtime());
            if (target.matchesDetails(cached) && pending.provider.isLoadedDetailsContextCurrent(cached)
                    && (target.kind != com.auras.orbit.providers.MediaKind.SERIES || target.episode(cached) != null)) {
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_DETAILS_CACHE_HIT);
                prepareContinueResume(pending, generation, cached);
            } else if (ContinueResumeTarget.usableLocator(target.seed.detailUrl)) {
                requestContinueResumeDetails(pending, generation, target.seed, false);
            } else requestContinueResumeSearch(pending, generation);
        } catch (RuntimeException unavailable) {
            failContinueResume(pending, "Orbit could not restore provider details.");
        }
    }

    private void requestContinueResumeDetails(DeferredProviderPlayback pending, int generation,
            com.auras.orbit.providers.MediaItem seed, boolean recovered) {
        if (!isDeferredProviderContextCurrent() || !currentResumeProgress(pending)) {
            failContinueResume(pending, "The saved playback or provider changed.");
            return;
        }
        final int step = ++continueResumeStep;
        OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_DETAILS_REQUEST);
        try {
            continueResumeBatch = providerOperationCoordinator.loadDetails(pending.provider, seed.detailUrl,
                    30_000L, outcomes -> main.post(() -> {
                if (!currentContinueResume(pending, generation, step)) return;
                ProviderOutcome<com.auras.orbit.providers.MediaItem> outcome =
                        outcomes == null || outcomes.isEmpty() ? null : outcomes.get(0);
                if (outcome != null && !outcome.isTerminal()) return;
                continueResumeBatch = null;
                if (!isDeferredProviderContextCurrent() || !currentResumeProgress(pending)) {
                    failContinueResume(pending, "The saved playback or provider changed.");
                    return;
                }
                ContinueResumeTarget target = pending.resumeTarget;
                com.auras.orbit.providers.MediaItem details = outcome != null
                        && outcome.status == ProviderOutcome.Status.SUCCESS ? outcome.value : null;
                if (target.matchesDetails(details) && (target.kind != com.auras.orbit.providers.MediaKind.SERIES
                        || target.episode(details) != null)) {
                    if (target.cache != null) target.cache.put(pending.provider, pending.profileId,
                            seed, details, SystemClock.elapsedRealtime());
                    prepareContinueResume(pending, generation, details);
                } else if (!recovered) requestContinueResumeSearch(pending, generation);
                else failContinueResume(pending, "The exact saved title or episode could not be restored.");
            }));
        } catch (RuntimeException unavailable) {
            if (!recovered) requestContinueResumeSearch(pending, generation);
            else failContinueResume(pending, "Provider details are unavailable.");
        }
    }

    private void requestContinueResumeSearch(DeferredProviderPlayback pending, int generation) {
        if (!isDeferredProviderContextCurrent() || !currentResumeProgress(pending)
                || !pending.provider.descriptor().titleSearch) {
            failContinueResume(pending, "The saved provider listing is unavailable.");
            return;
        }
        int step = ++continueResumeStep;
        ContinueResumeTarget target = pending.resumeTarget;
        com.auras.orbit.providers.SearchType type = target.kind == com.auras.orbit.providers.MediaKind.SERIES
                ? com.auras.orbit.providers.SearchType.SERIES : com.auras.orbit.providers.SearchType.MOVIES;
        OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_SEARCH_REQUEST);
        try {
            continueResumeBatch = providerOperationCoordinator.search(Collections.singletonList(pending.provider),
                    new com.auras.orbit.providers.SearchRequest(target.saved.title, type, 1),
                    30_000L, outcomes -> main.post(() -> {
                if (!currentContinueResume(pending, generation, step)) return;
                ProviderOutcome<List<com.auras.orbit.providers.AttributedSearchHit>> outcome =
                        outcomes == null || outcomes.isEmpty() ? null : outcomes.get(0);
                if (outcome != null && !outcome.isTerminal()) return;
                continueResumeBatch = null;
                com.auras.orbit.providers.MediaItem exact = outcome != null
                        && outcome.status == ProviderOutcome.Status.SUCCESS
                        ? target.exactSearchMatch(outcome.value) : null;
                if (exact != null && ContinueResumeTarget.usableLocator(exact.detailUrl)) {
                    requestContinueResumeDetails(pending, generation, exact, true);
                } else failContinueResume(pending, "No exact current listing was found.");
            }));
        } catch (RuntimeException unavailable) {
            failContinueResume(pending, "Provider search is unavailable.");
        }
    }

    private void prepareContinueResume(DeferredProviderPlayback pending, int generation,
            com.auras.orbit.providers.MediaItem details) {
        int step = ++continueResumeStep;
        ContinueResumeTarget target = pending.resumeTarget;
        try {
            continueResumePreparation = RESUME_PREPARATION.submit(() -> {
                try {
                    if (Thread.currentThread().isInterrupted()) return;
                    com.auras.orbit.providers.MediaItem.EpisodeItem selected = target.episode(details);
                    if (target.kind == com.auras.orbit.providers.MediaKind.SERIES && selected == null)
                        throw new IllegalStateException("Exact saved episode unavailable");
                    PlaybackRequest.MediaMetadata media = target.media(details);
                    PlaybackRequest.EpisodeMetadata episode = selected == null
                            ? PlaybackRequest.EpisodeMetadata.EMPTY : target.metadata(selected);
                    String payload = selected == null ? details.providerData : selected.providerData;
                    boolean alternatives = false;
                    for (MediaProvider provider : pending.providers) {
                        if (provider != pending.provider && isCurrentProviderRegistration(provider, pending.profileId)) {
                            alternatives = true;
                            break;
                        }
                    }
                    if (payload.trim().isEmpty() && !alternatives)
                        throw new IllegalStateException("No available playback target");
                    ContinueResumeTarget.Navigation navigation;
                    try { navigation = target.navigation(details, selected, media, alternatives); }
                    catch (java.util.concurrent.CancellationException cancelled) { return; }
                    catch (RuntimeException optional) { navigation = new ContinueResumeTarget.Navigation(); }
                    DeferredProviderPlayback resolved;
                    try {
                        resolved = new DeferredProviderPlayback(pending.profileId, pending.provider,
                                payload, media, episode, target.saved.progressMs, navigation.queue,
                                navigation.catalogue, pending.availabilityCheck);
                    } catch (RuntimeException optional) {
                        resolved = new DeferredProviderPlayback(pending.profileId, pending.provider,
                                payload, media, episode, target.saved.progressMs, Collections.emptyList(),
                                Collections.emptyList(), pending.availabilityCheck);
                    }
                    resolved.providers = pending.providers;
                    resolved.details = details;
                    resolved.resumeTarget = target;
                    resolved.discoveryArtwork = new DiscoveryArtwork(details.posterUrl, details.backgroundPosterUrl, null);
                    final DeferredProviderPlayback ready = resolved;
                    if (Thread.currentThread().isInterrupted()) return;
                    main.post(() -> {
                        if (!currentContinueResume(pending, generation, step)) return;
                        continueResumePreparation = null;
                        if (!isDeferredProviderContextCurrent() || !currentResumeProgress(pending)) {
                            failContinueResume(pending, "The saved playback or provider changed.");
                            return;
                        }
                        deferredProviderPlayback = ready;
                        OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_IDENTITY_READY);
                        showProviderResolutionState("Finding links…", true);
                        startDeferredProviderResolution();
                    });
                } catch (RuntimeException unavailable) {
                    main.post(() -> {
                        if (currentContinueResume(pending, generation, step))
                            failContinueResume(pending, "The saved episode or playback data is unavailable.");
                    });
                }
            });
        } catch (RuntimeException unavailable) {
            failContinueResume(pending, "Playback preparation is busy.");
        }
    }

    private void startDeferredProviderResolution() {
        DeferredProviderPlayback pending = deferredProviderPlayback;
        if (pending != null && pending.resumeTarget != null && pending.details == null
                && getApplication() instanceof OrbitApplication) {
            startContinueResumeResolution(pending);
            return;
        }
        if (pending != null && pending.resumeTarget != null && !currentResumeProgress(pending)) {
            failContinueResume(pending, "The saved playback changed.");
            return;
        }
        if (pending == null || !(getApplication() instanceof OrbitApplication)) {
            showProviderResolutionState("Orbit could not start this provider link lookup. Return to Details and try again.", false);
            return;
        }
        if (pending.details == null && (!pending.provider.descriptor().playback || !pending.provider.descriptor().links)) {
            showProviderResolutionState("This provider no longer supports playback. Return to Details to choose another title.", false);
            return;
        }
        if (!isDeferredProviderContextCurrent()) {
            showProviderResolutionState("The active profile or provider changed. Return to Details to choose a current title.", false);
            return;
        }
        OrbitApplication application = (OrbitApplication) getApplication();
        providerOperationCoordinator = application.getProviderOperationCoordinator();
        if (providerOperationCoordinator == null) {
            showProviderResolutionState("Orbit could not start this provider link lookup. Return to Details and try again.", false);
            return;
        }
        final int generation = ++providerResolutionGeneration;
        initialLinkHandoffStarted = false;
        providerResolutionTerminal = false;
        firstDeferredProviderLinkMarked = false;
        deferredProviderResolutionTrace = OrbitStartupDiagnostics.beginAsync(
                OrbitStartupDiagnostics.AsyncStage.PLAYER_PROVIDER_LINK_RESOLUTION);
        try {
            if (pending.details != null) {
                unifiedProviders = pending.providers;
                unifiedDetails = pending.details;
                PlaybackTargetIdentity identity = unifiedIdentity(pending.episode);
                if (identity == null) throw new IllegalArgumentException("Invalid original title identity");
                unifiedInitialBatch = beginUnifiedDiscovery(pending.provider, pending.profileId,
                        pending.providerItemId, identity, coalescedDiscoveryListener(outcomes ->
                                onUnifiedInitialLinks(generation, outcomes)));
                return;
            }
            if (cacheableMedia(pending.media)) {
                ProviderOutcome<ProviderLinkResult> cached = providerOperationCoordinator.cachedPlaybackOutcome(
                        pending.provider, pending.profileId, pending.providerItemId, true);
                if (cached != null && initialPlayableSourceCount(cached.value) > 0) {
                    activeLinksFromCache = true;
                    completeInitialLinkDiscovery(false, cached);
                    return;
                }
            }
            long timeoutMs = ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(
                    pending.provider);
            providerLinksBatch = providerOperationCoordinator.loadLinksProgressively(
                    pending.provider, pending.providerItemId, false, timeoutMs, outcomes -> main.post(() ->
                            onDeferredProviderLinksChanged(generation, outcomes)));
        } catch (RuntimeException error) {
            finishDeferredProviderResolutionTrace();
            providerLinksBatch = null;
            providerResolutionTerminal = true;
            if (request == null) {
                showProviderResolutionState("Orbit could not start this provider link lookup. Return to Details and try again.", false);
            } else {
                showStatus("Orbit could not continue looking for additional links.");
            }
        }
    }

    private PlaybackTargetIdentity unifiedIdentity(PlaybackRequest.EpisodeMetadata episode) {
        if (unifiedDetails == null || playbackProviderRegistration == null) return null;
        com.auras.orbit.providers.MediaItem.EpisodeItem chosen = null;
        if (unifiedDetails.kind == com.auras.orbit.providers.MediaKind.SERIES) {
            for (com.auras.orbit.providers.MediaItem.EpisodeItem item : unifiedDetails.episodes) {
                if (episode != null && item.stableId.equals(episode.id)) {
                    if (chosen != null) return null;
                    chosen = item;
                }
            }
            if (chosen == null) return null;
        }
        return PlaybackTargetIdentity.fromDetails(playbackProviderRegistration.descriptor().id,
                unifiedDetails, chosen);
    }

    private ProviderBatch.Listener<UnifiedPlaybackDiscovery.OwnedResult> coalescedDiscoveryListener(
            java.util.function.Consumer<List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>>> deliver){
        DiscoveryUpdateCoalescer<List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>>> updates=
                new DiscoveryUpdateCoalescer<>(task->main.postDelayed(task,75L),deliver);
        return updates::accept;
    }

    private ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> beginUnifiedDiscovery(
            MediaProvider provider, String profile, String payload, PlaybackTargetIdentity identity,
            ProviderBatch.Listener<UnifiedPlaybackDiscovery.OwnedResult> listener) {
        discoveryProjection.clear();
        OrbitApplication app = (OrbitApplication) getApplication();
        ResolvedProviderTarget original = isCurrentProviderRegistration(provider, profile)
                && !TextUtils.isEmpty(payload) && !payload.trim().isEmpty()
                ? new ResolvedProviderTarget(provider, profile, payload) : null;
        return providerOperationCoordinator.discoverPlaybackLinks(unifiedProviders, original,
                profile, identity, app.getTmdbTitleMetadataRepository(),
                ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(provider), listener);
    }

    private boolean allUnifiedTerminal(List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes) {
        for (ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome : outcomes)
            if (!outcome.isTerminal()) return false;
        return true;
    }

    private void onUnifiedInitialLinks(int generation,
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes) {
        if (generation != providerResolutionGeneration || initialLinkHandoffStarted
                || deferredProviderPlayback == null || isFinishing() || isDestroyed()) return;
        if (!isDeferredProviderContextCurrent()) {
            cancelInitialProviderLinkResolutionForEpisodeTransition();
            showProviderResolutionState("The active profile or title changed. Return to Details.", false);
            return;
        }
        if (allUnifiedTerminal(outcomes)) {
            finishUnifiedInitial(false);
            return;
        }
        long projectionStarted=System.nanoTime();
        List<PlaybackRequest.Source> sources = discoveryProjection.project(outcomes);
        com.auras.orbit.providers.DiscoveryTiming.record(-1,0,"initial-ui-projection",System.nanoTime()-projectionStarted);
        PlaybackDiscoveryPresentation presentation=PlaybackDiscoveryPresentation.from(outcomes,sources,false);
        if (tvLinkDiscoveryView != null) {
            tvLinkDiscoveryView.updateProviders(presentation);
            tvLinkDiscoveryView.updateSources(sources);
        }
        if (phoneLinkDiscoveryView != null) {
            phoneLinkDiscoveryView.updateProviders(presentation);
            phoneLinkDiscoveryView.updateSources(sources);
        }
        updateSkipLinkButton(skipLinkLoadingButton, sources.size());
        if (!sources.isEmpty() && !firstDeferredProviderLinkMarked) {
            firstDeferredProviderLinkMarked = true;
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_PROVIDER_LINK);
        }
    }

    private static void reportDiscovery(PlaybackDiscoveryPresentation presentation,String phase) {
        android.util.Log.i("OrbitDiscovery",phase+" "+presentation.summary()+" accepted="+presentation.accepted);
        int ordinal=0;
        for(PlaybackDiscoveryPresentation.Row row:presentation.rows)
            android.util.Log.i("OrbitDiscovery",phase+" provider="+(++ordinal)+" "+row.state
                    +" identity="+row.identity+" returned="+row.returned+" accepted="+row.accepted+" cached="+row.cached);
    }

    private void cacheOwnedResults(List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes) {
        for (ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome : outcomes) {
            if (outcome.status != ProviderOutcome.Status.SUCCESS || outcome.value == null
                    || outcome.value.fromCache || !outcome.value.target.isCurrent()) continue;
            ResolvedProviderTarget target = outcome.value.target;
            if (!target.permitsCacheReuse()) continue;
            try {
                providerOperationCoordinator.playbackLinkCache().put(target.provider, target.profileId,
                        target.payloadFor(target.provider), outcome.value.result, true,
                        SystemClock.elapsedRealtime());
            } catch (RuntimeException stale) { /* registration changed */ }
        }
    }

    private void beginResumeSourceBinding(ContinueResumeTarget target) {
        resumeSourceBindingActive = target != null;
        resumeRequiresExplicitSourceSelection = target != null;
        resumeHasReachedReady = false;
        resumePinnedProviderId = target == null ? "" : target.saved.sourceId;
        resumePinnedSourceFingerprint = target == null
                ? "" : target.saved.resumeSourceFingerprint;
    }

    private PlaybackRequest.Source automaticResumeSource(PlaybackRequest candidateRequest) {
        if (candidateRequest == null) return null;
        if (!resumeSourceBindingActive) return candidateRequest.getDefaultSource();
        PlaybackRequest.Source pinned = ContinueResumeTarget.uniquePinnedSource(
                candidateRequest.sources, resumePinnedProviderId, resumePinnedSourceFingerprint);
        if (pinned == null) {
            resumeRequiresExplicitSourceSelection = true;
            return null;
        }
        resumeRequiresExplicitSourceSelection = false;
        candidateRequest.defaultSourceId = pinned.id;
        return pinned;
    }

    private void updateResumeSourceBindingFromReady(PlaybackRequest.Source readySource) {
        if (!resumeSourceBindingActive || request == null || readySource == null) return;
        String providerId = ContinueResumeTarget.providerIdForSource(
                readySource, request.media.providerId);
        String fingerprint = readySource.stableProviderLinkFingerprint();
        resumePinnedProviderId = providerId;
        resumePinnedSourceFingerprint = fingerprint;
        resumeHasReachedReady = true;
        resumeRequiresExplicitSourceSelection = providerId.isEmpty() || fingerprint.isEmpty();
    }

    private void clearResumeSourceBinding() {
        resumeSourceBindingActive = false;
        resumeRequiresExplicitSourceSelection = false;
        resumeHasReachedReady = false;
        resumePinnedProviderId = "";
        resumePinnedSourceFingerprint = "";
    }

    private void showResumeSourceSelectionRequired() {
        showStatus("The saved source is unavailable. Choose a source to continue.");
        setControlsVisible(true);
    }

    private void finishUnifiedInitial(boolean skipped) {
        if (unifiedInitialBatch == null || initialLinkHandoffStarted || !isDeferredProviderContextCurrent()) return;
        if (!currentResumeProgress(deferredProviderPlayback)) {
            unifiedInitialBatch.close();
            unifiedInitialBatch = null;
            providerResolutionGeneration++;
            cancelDeferredProviderResolutionTrace();
            providerResolutionTerminal = true;
            showProviderResolutionState("The saved playback changed. Return to Continue Watching.", false);
            return;
        }
        initialLinkHandoffStarted = true;
        providerResolutionGeneration++;
        discoveryProjection.clear();
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> frozen = unifiedInitialBatch.closeAndSnapshot();
        unifiedInitialBatch = null;
        if (skipped) cancelDeferredProviderResolutionTrace(); else finishDeferredProviderResolutionTrace();
        providerResolutionTerminal = true;
        DeferredProviderPlayback pending = deferredProviderPlayback;
        List<PlaybackRequest.Source> sources = PlaybackRequest.ownedSources(frozen);
        beginResumeSourceBinding(pending.resumeTarget);
        if (!sources.isEmpty() && !firstDeferredProviderLinkMarked) {
            firstDeferredProviderLinkMarked = true;
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_PROVIDER_LINK);
        }
        PlaybackDiscoveryPresentation presentation=PlaybackDiscoveryPresentation.from(frozen,sources,skipped);
        reportDiscovery(presentation,"initial");
        if (sources.isEmpty()) {
            showProviderResolutionState("No playable links available. Retry or press Back to exit.", false);
            if(tvLinkDiscoveryView!=null)tvLinkDiscoveryView.updateProviders(presentation);
            if(phoneLinkDiscoveryView!=null)phoneLinkDiscoveryView.updateProviders(presentation);
            return;
        }
        try {
            PlaybackRequest resolved = new PlaybackRequest(pending.profileId, pending.media,
                    pending.episode, sources, sources.get(0).id, Collections.emptyList(),
                    pending.queue, pending.initialPositionMs).withEpisodeCatalogue(pending.episodeCatalogue);
            SourcePreferences.apply(this, resolved);
            resolved.activateProviderHooks(providerOperationCoordinator);
            cacheOwnedResults(frozen);
            request = resolved;
            PlaybackRequest.Source initialSource = automaticResumeSource(resolved);
            currentSource = initialSource == null ? request.getDefaultSource() : initialSource;
            deferredProviderPlayback = null;
            skipLinkLoadingButton = null;
            releaseUnreferencedSubtitleDocumentGrants();
            buildPlayerSurface();
            buildPlayer();
            if (initialSource != null) {
                loadSource(initialSource, request.initialPositionMs, true);
                requestDiscoveredSkipSegments();
            } else if (resumeSourceBindingActive) {
                showResumeSourceSelectionRequired();
            }
            if (!request.ephemeral) main.postDelayed(progressTask, PROGRESS_INTERVAL_MS);
        } catch (RuntimeException failure) {
            if (request != null) request.closeProviderHooks();
            request = null;
            showProviderResolutionState("Orbit could not open the resolved sources. Return to Details.", false);
        }
    }

    private boolean isDeferredProviderContextCurrent() {
        DeferredProviderPlayback pending = deferredProviderPlayback;
        if (pending == null || isFinishing() || isDestroyed()) return false;
        if (!(getApplication() instanceof OrbitApplication)) return false;
        OrbitApplication application = (OrbitApplication) getApplication();
        com.auras.orbit.profile.LocalProfileStore.Profile active =
                application.getLocalProfileStore().getActiveProfile();
        if (active == null || !active.id.equals(pending.profileId)) return false;
        try {
            return pending.availabilityCheck.isAvailable(pending.profileId, pending.provider);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void onDeferredProviderLinksChanged(int generation,
            List<ProviderOutcome<ProviderLinkResult>> outcomes) {
        if (generation != providerResolutionGeneration || deferredProviderPlayback == null
                || isFinishing() || isDestroyed()) return;
        ProviderOutcome<ProviderLinkResult> outcome = outcomes == null || outcomes.isEmpty()
                ? null : outcomes.get(0);
        if (!isDeferredProviderContextCurrent()) {
            finishDeferredProviderResolutionTrace();
            providerResolutionTerminal = true;
            if (providerLinksBatch != null) providerLinksBatch.close();
            providerLinksBatch = null;
            deferredProviderPlayback = null;
            String message = "The active profile, title, or provider changed. Return to Details to choose a current title.";
            if (request == null) showProviderResolutionState(message, false);
            else showStatus(message);
            return;
        }
        if (initialLinkHandoffStarted) return;
        if (outcome != null && outcome.status == ProviderOutcome.Status.LOADING) {
            List<PlaybackRequest.Source> sources = initialPlayableSources(outcome.value);
            int count = sources.size();
            if (tvLinkDiscoveryView != null) tvLinkDiscoveryView.updateSources(sources);
            if (phoneLinkDiscoveryView != null) phoneLinkDiscoveryView.updateSources(sources);
            updateSkipLinkButton(skipLinkLoadingButton, count);
            if (count > 0 && !firstDeferredProviderLinkMarked) {
                firstDeferredProviderLinkMarked = true;
                OrbitStartupDiagnostics.mark(
                        OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_PROVIDER_LINK);
            }
            return;
        }
        completeInitialLinkDiscovery(false, outcome);
    }

    private static boolean cacheableMedia(PlaybackRequest.MediaMetadata media) {
        return media != null && ("MOVIE".equalsIgnoreCase(media.mediaType)
                || "SERIES".equalsIgnoreCase(media.mediaType));
    }

    private void rememberPlaybackLinks(MediaProvider provider, String profile, String payload,
            ProviderOutcome<ProviderLinkResult> outcome) {
        if (providerOperationCoordinator == null || outcome == null || outcome.value == null
                || outcome.status == ProviderOutcome.Status.CANCELLED) return;
        providerOperationCoordinator.playbackLinkCache().put(provider, profile, payload,
                outcome.value, outcome.status == ProviderOutcome.Status.SUCCESS,
                SystemClock.elapsedRealtime());
    }

    private int initialPlayableSourceCount(ProviderLinkResult result) {
        return initialPlayableSources(result).size();
    }

    private List<PlaybackRequest.Source> initialPlayableSources(ProviderLinkResult result) {
        DeferredProviderPlayback pending = deferredProviderPlayback;
        if (pending == null || result == null) return Collections.emptyList();
        try {
            return PlaybackRequest.fromProviderLinkResult(pending.profileId, "", pending.media,
                    pending.episode, result, pending.provider.descriptor().name,
                    pending.initialPositionMs, pending.queue).sources;
        } catch (RuntimeException invalid) { return Collections.emptyList(); }
    }

    private void updateSkipLinkButton(Button button, int count) {
        if (button == null) return;
        boolean becameAvailable = count > 0 && !button.isEnabled();
        button.setText(getString(R.string.player_skip_loading_count, count));
        button.setEnabled(count > 0);
        if (becameAvailable && television) button.requestFocus();
    }

    private void skipInitialLinkDiscovery() {
        if (unifiedInitialBatch != null) {
            if (!PlaybackRequest.ownedSources(unifiedInitialBatch.snapshot()).isEmpty()) finishUnifiedInitial(true);
            return;
        }
        if (initialLinkHandoffStarted || !isDeferredProviderContextCurrent()
                || providerLinksBatch == null) return;
        List<ProviderOutcome<ProviderLinkResult>> snapshot = providerLinksBatch.snapshot();
        ProviderOutcome<ProviderLinkResult> latest = snapshot.isEmpty() ? null : snapshot.get(0);
        if (latest == null || initialPlayableSourceCount(latest.value) == 0) return;
        completeInitialLinkDiscovery(true, latest);
    }

    private void completeInitialLinkDiscovery(boolean skipped,
            ProviderOutcome<ProviderLinkResult> outcome) {
        if (initialLinkHandoffStarted || !isDeferredProviderContextCurrent()) return;
        initialLinkHandoffStarted = true;
        providerResolutionGeneration++;
        ProviderBatch<ProviderLinkResult> batch = providerLinksBatch;
        providerLinksBatch = null;
        if (batch != null) {
            List<ProviderOutcome<ProviderLinkResult>> frozen = batch.closeAndSnapshot();
            if (!frozen.isEmpty()) outcome = frozen.get(0);
        }
        if (skipped) cancelDeferredProviderResolutionTrace();
        else finishDeferredProviderResolutionTrace();
        providerResolutionTerminal = true;
        if (outcome != null && outcome.status != ProviderOutcome.Status.CANCELLED
                && initialPlayableSourceCount(outcome.value) > 0) {
            DeferredProviderPlayback pending = deferredProviderPlayback;
            if (cacheableMedia(pending.media) && !activeLinksFromCache) {
                rememberPlaybackLinks(pending.provider, pending.profileId, pending.providerItemId, outcome);
            }
            activeLinkPayload = pending.providerItemId;
            activeLinkProvider = pending.provider;
            refreshedExhaustedLinks = false;
            consumeProviderLinkSnapshot(outcome.value);
        }
        if (request != null) {
            deferredProviderPlayback = null;
            skipLinkLoadingButton = null;
        } else {
            showProviderResolutionState("No playable links available. Retry or press Back to exit.", false);
        }
    }

    private void finishDeferredProviderResolutionTrace() {
        OrbitStartupDiagnostics.AsyncToken token = deferredProviderResolutionTrace;
        deferredProviderResolutionTrace = null;
        if (token != null) token.finish();
    }

    private void cancelDeferredProviderResolutionTrace() {
        if (deferredProviderResolutionTrace != null && !providerResolutionTerminal) {
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage
                    .PLAYER_PROVIDER_LINK_RESOLUTION_CANCELLED);
        }
        finishDeferredProviderResolutionTrace();
    }

    private void finishFirstRenderedFrameTrace() {
        OrbitStartupDiagnostics.AsyncToken token = firstRenderedFrameTrace;
        firstRenderedFrameTrace = null;
        if (token != null) {
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage
                    .PLAYER_FIRST_RENDERED_FRAME_CANCELLED);
            token.finish();
        }
    }

    private void finishFirstStreamLoadTrace(OrbitStartupDiagnostics.InstantStage outcome) {
        OrbitStartupDiagnostics.AsyncToken token = firstStreamLoadTrace;
        firstStreamLoadTrace = null;
        if (token == null) return;
        if (outcome == OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_COMPLETED) {
            firstStreamLoadCompleted = true;
        }
        OrbitStartupDiagnostics.mark(outcome);
        token.finish();
    }

    private void consumeProviderLinkSnapshot(ProviderLinkResult result) {
        DeferredProviderPlayback pending = deferredProviderPlayback;
        if (pending == null || result == null) return;
        if (request == null) {
            beginResumeSourceBinding(pending.resumeTarget);
            PlaybackRequest firstRequest;
            try {
                firstRequest = PlaybackRequest.fromProviderLinkResult(pending.profileId,
                        "", pending.media, pending.episode, result,
                        pending.provider.descriptor().name, pending.initialPositionMs,
                        pending.queue).withEpisodeCatalogue(pending.episodeCatalogue);
            } catch (IllegalArgumentException noPlayableCandidateYet) {
                return;
            }
            SourcePreferences.apply(this, firstRequest);
            firstRequest.activateProviderHooks(providerOperationCoordinator);
            request = firstRequest;
            PlaybackRequest.Source initialSource = automaticResumeSource(firstRequest);
            currentSource = initialSource == null ? request.getDefaultSource() : initialSource;
            releaseUnreferencedSubtitleDocumentGrants();
            buildPlayerSurface();
            buildPlayer();
            if (initialSource != null) {
                loadSource(initialSource, request.initialPositionMs, true);
                requestDiscoveredSkipSegments();
            } else if (resumeSourceBindingActive) {
                showResumeSourceSelectionRequired();
            }
            if (!request.ephemeral) main.postDelayed(progressTask, PROGRESS_INTERVAL_MS);
            return;
        }

        PlaybackRequest.Source activeSource = currentSource;
        List<PlaybackRequest.Subtitle> previousSubtitles = activeSource == null
                ? Collections.emptyList() : new ArrayList<>(activeSource.subtitles);
        request.mergeProviderLinkResult(result, pending.provider.descriptor().name,
                providerOperationCoordinator);
        refreshProviderSourceLabels();
        if (activeSource != null && activeSource == currentSource
                && !sameProviderSubtitles(previousSubtitles, activeSource.subtitles)
                && player != null && !sourceFailoverPending) {
            long resumePositionMs = safeCurrentPositionForSourceChange();
            boolean playWhenReady = player.getPlayWhenReady();
            loadSource(activeSource, resumePositionMs, playWhenReady);
        }
        if (sourceFailoverPending) continueSourceFailover();
    }

    private static boolean sameProviderSubtitles(List<PlaybackRequest.Subtitle> first,
            List<PlaybackRequest.Subtitle> second) {
        if (first == second) return true;
        if (first == null || second == null || first.size() != second.size()) return false;
        for (int index = 0; index < first.size(); index++) {
            PlaybackRequest.Subtitle left = first.get(index);
            PlaybackRequest.Subtitle right = second.get(index);
            if (left == null || right == null || !left.id.equals(right.id)
                    || !left.uri.equals(right.uri) || !left.mimeType.equals(right.mimeType)) return false;
        }
        return true;
    }

    private void refreshProviderSourceLabels() {
        if (request == null) return;
        if (sourcesButton != null) {
            sourcesButton.setText(sourceButtonLabel());
            if (!television) updatePhoneSourcesDescription(sourcesButton);
        }
        if (currentSource != null) {
            String caption = sourceCaption(currentSource)
                    + subtitleCaption(subtitlesEnabled ? selectedSubtitleId : "");
            if (infoView != null) infoView.setText(caption);
            updateTvSourceCaption();
        }
        updateProviderDialogRows();
    }

    private void updateProviderDialogRows() {
        if (request == null || sourcesDialog == null || !sourcesDialog.isShowing()
                || providerSourceRows == null || providerSourceAdapter == null
                || providerSourceLayoutManager == null || providerSubtitleRows == null
                || providerSelectionCaption == null) return;
        final int refreshGeneration = ++providerSourceRefreshGeneration;
        View focused = getCurrentFocus();
        Object focusedTagValue = focused == null ? null : focused.getTag();
        String focusedTag = focusedTagValue instanceof String ? (String) focusedTagValue : null;
        String focusedSourceId = sourceIdFromProviderSourceRowFocusTag(focusedTag);
        int firstVisible = providerSourceLayoutManager.findFirstVisibleItemPosition();
        View firstVisibleRow = firstVisible < 0 ? null
                : providerSourceLayoutManager.findViewByPosition(firstVisible);
        int firstVisibleOffset = firstVisibleRow == null ? 0 : firstVisibleRow.getTop();
        int focusedSourcePosition = sourceIndexForId(request.sources, focusedSourceId);
        int focusedSourceOffset = focused == null ? 0 : focused.getTop();
        if (providerSourceHeading != null) {
            providerSourceHeading.setText(television
                    ? "LINKS · " + request.sources.size()
                    : "VIDEO LINKS · " + request.sources.size() + " AVAILABLE");
        }
        providerSourceAdapter.refresh();
        if (dialogSource != null && dialogSubtitleId.startsWith("external:")
                && !hasSubtitleId(dialogSource,
                        dialogSubtitleId.substring("external:".length()))) {
            dialogSubtitleId = "";
        }
        refreshProviderSubtitleRowsIfNeeded();
        providerSelectionCaption.setText(providerDialogSelectionCaption(dialogSource,
                dialogSubtitleId));
        if (focusedSourcePosition >= 0) {
            providerSourceLayoutManager.scrollToPositionWithOffset(focusedSourcePosition,
                    focusedSourceOffset);
            String sourceId = focusedSourceId;
            providerSourceRows.post(() -> {
                if (refreshGeneration != providerSourceRefreshGeneration
                        || providerSourceRows == null || providerSourceLayoutManager == null
                        || !isProviderSourceRowFocused(sourceId)) return;
                int sourcePosition = sourceIndexForId(request.sources, sourceId);
                if (sourcePosition < 0) return;
                providerSourceLayoutManager.scrollToPositionWithOffset(sourcePosition,
                        focusedSourceOffset);
                providerSourceRows.post(() -> {
                    if (refreshGeneration != providerSourceRefreshGeneration
                            || providerSourceRows == null || providerSourceLayoutManager == null
                            || !isProviderSourceRowFocused(sourceId)) return;
                    int restoredPosition = sourceIndexForId(request.sources, sourceId);
                    View restored = restoredPosition < 0 ? null
                            : providerSourceLayoutManager.findViewByPosition(restoredPosition);
                    if (restored != null) restored.requestFocus();
                });
            });
        } else if (firstVisible >= 0) {
            providerSourceLayoutManager.scrollToPositionWithOffset(firstVisible,
                    firstVisibleOffset);
        }
    }

    private boolean isProviderSourceRowFocused(String sourceId) {
        View focused = getCurrentFocus();
        Object tag = focused == null ? null : focused.getTag();
        return sourceId != null && sourceId.equals(sourceIdFromProviderSourceRowFocusTag(
                tag instanceof String ? (String) tag : null));
    }

    private void refreshProviderSubtitleRowsIfNeeded() {
        PlaybackRequest.Source source = dialogSource;
        if (providerSubtitleRows == null || providerSelectionCaption == null || source == null) return;
        String sourceId = source.id;
        String activeSourceId = currentSource == null ? "" : currentSource.id;
        boolean unchanged = sourceId.equals(providerSubtitleRowsSourceId)
                && activeSourceId.equals(providerSubtitleRowsActiveSourceId)
                && TextUtils.equals(dialogSubtitleId, providerSubtitleRowsSelectionId)
                && source.unsupportedSubtitleCount == providerSubtitleRowsUnsupportedCount
                && sameSubtitleMenuData(providerSubtitleRowsSnapshot, source.subtitles);
        if (unchanged) return;
        refillSubtitleRowsPreservingFocus(providerSubtitleRows, source, providerSelectionCaption);
        providerSelectionCaption.setText(providerDialogSelectionCaption(source, dialogSubtitleId));
    }

    private static boolean sameSubtitleMenuData(List<PlaybackRequest.Subtitle> first,
            List<PlaybackRequest.Subtitle> second) {
        if (first == second) return true;
        if (first == null || second == null || first.size() != second.size()) return false;
        for (int index = 0; index < first.size(); index++) {
            PlaybackRequest.Subtitle left = first.get(index);
            PlaybackRequest.Subtitle right = second.get(index);
            if (left == null || right == null || !left.id.equals(right.id)
                    || !left.label.equals(right.label) || !left.language.equals(right.language)
                    || !left.uri.equals(right.uri) || !left.mimeType.equals(right.mimeType)
                    || left.selectionFlags != right.selectionFlags
                    || !left.headers.equals(right.headers)) return false;
        }
        return true;
    }

    private void rememberProviderSubtitleRows(PlaybackRequest.Source source) {
        if (source == null) {
            providerSubtitleRowsSourceId = "";
            providerSubtitleRowsSnapshot = Collections.emptyList();
            providerSubtitleRowsUnsupportedCount = 0;
        } else {
            providerSubtitleRowsSourceId = source.id;
            providerSubtitleRowsSnapshot = new ArrayList<>(source.subtitles);
            providerSubtitleRowsUnsupportedCount = source.unsupportedSubtitleCount;
        }
        providerSubtitleRowsActiveSourceId = currentSource == null ? "" : currentSource.id;
        providerSubtitleRowsSelectionId = dialogSubtitleId;
    }

    private void buildPlayerSurface() {
        clearTvLinkDiscovery();
        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setUseController(false);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setKeepContentOnPlayerReset(true);
        applySavedSubtitleStyle();
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));

        controlsScrim = new View(this);
        controlsScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                television ? new int[]{0xCC000000, 0x00000000, 0x00000000, 0xD9000000}
                        : new int[]{0xB8000000, 0x00000000, 0x00000000, 0xC8000000}));
        controlsScrim.setClickable(false);
        root.addView(controlsScrim, new FrameLayout.LayoutParams(-1, -1));

        topBar = television ? new LinearLayout(this) : new PhonePlayerChrome.Header(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setPadding(dp(television ? 0 : 8), dp(5), dp(television ? 20 : 8), dp(8));
        LinearLayout phoneIdentity = television ? null : new LinearLayout(this);
        if (phoneIdentity != null) {
            phoneIdentity.setGravity(Gravity.CENTER_VERTICAL);
            phoneIdentity.setPaddingRelative(0,0,dp(4),0);
            topBar.addView(phoneIdentity, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(topBar, topParams);

        LinearLayout titleBlock = new LinearLayout(this);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        titleBlock.setGravity(Gravity.CENTER_VERTICAL);
        titleView = text(request.media.title, television ? 18 : 19, TEXT, true);
        // The vertical LinearLayout gives its text children the full lane width, so center the
        // rendered phone text directly while retaining the TV title's left alignment.
        titleView.setGravity(television ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
        String initialEpisodeCaption = television ? episodeCaption() : phoneTitleCaption();
        episodeView = text(initialEpisodeCaption, television ? 7 : 11, MUTED, false);
        episodeView.setGravity(television ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
        episodeView.setVisibility(television || initialEpisodeCaption.isEmpty()
                ? View.GONE : View.VISIBLE);
        titleBlock.addView(titleView);
        titleBlock.addView(episodeView, marginParams(-2, -2, 0, dp(3), 0, 0));

        LinearLayout navActions = new LinearLayout(this);
        navActions.setGravity(Gravity.CENTER_VERTICAL);
        navActions.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout backButton = playerNavigationButton(
                "Stop playback and return to title details", v -> finishPlayback(StopReason.USER_EXIT));
        Drawable backChevron = AppCompatResources.getDrawable(this,
                R.drawable.orbit_player_back_chevron);
        if (backChevron != null) {
            backChevron = backChevron.mutate();
            backChevron.setTint(Color.WHITE);
            ImageView backGlyph = playerNavigationGlyph(backChevron, dp(PlayerNavigationStyle.ICON_DP), dp(PlayerNavigationStyle.ICON_DP));
            backButton.addView(backGlyph);
        }
        LinearLayout.LayoutParams backParams = PlayerNavigationStyle.layout(this, television, 5, 0);
        if (television) navActions.setMinimumHeight(dp(56));
        navActions.addView(backButton, backParams);
        if (television) {
            FrameLayout televisionReplayButton = playerNavigationButton(
                    "Replay from beginning", v -> replay());
            Drawable televisionReplayIcon = AppCompatResources.getDrawable(this,
                    R.drawable.orbit_player_replay);
            if (televisionReplayIcon != null) {
                televisionReplayIcon = televisionReplayIcon.mutate();
                televisionReplayIcon.setTint(Color.WHITE);
                televisionReplayButton.addView(playerNavigationGlyph(
                        televisionReplayIcon, dp(PlayerNavigationStyle.ICON_DP), dp(PlayerNavigationStyle.ICON_DP)));
            }
            restartButton = televisionReplayButton;
            backButton.setId(View.generateViewId());
            televisionReplayButton.setId(View.generateViewId());
            backButton.setNextFocusRightId(televisionReplayButton.getId());
            televisionReplayButton.setNextFocusLeftId(backButton.getId());
            LinearLayout.LayoutParams replayParams = PlayerNavigationStyle.layout(this, true, 6, 8);

            navActions.addView(televisionReplayButton, replayParams);

            nextEpisodeButton = createNextEpisodeNavigationButton();
            LinearLayout.LayoutParams nextParams = PlayerNavigationStyle.layout(this, true, 0, 10);
            navActions.addView(nextEpisodeButton, nextParams);
            episodeCatalogueButton = createEpisodeCatalogueNavigationButton();
            LinearLayout.LayoutParams catalogueParams = PlayerNavigationStyle.layout(this, true, 0, 7);
            navActions.addView(episodeCatalogueButton, catalogueParams);
            updateEpisodeCatalogueButton();
        } else {
            FrameLayout replayButton = playerNavigationButton("Replay from beginning", v -> replay());
            Drawable replayIcon = AppCompatResources.getDrawable(this,
                    R.drawable.orbit_player_replay);
            if (replayIcon != null) {
                replayIcon = replayIcon.mutate();
                replayIcon.setTint(Color.WHITE);
                replayButton.addView(playerNavigationGlyph(replayIcon, dp(PlayerNavigationStyle.ICON_DP), dp(PlayerNavigationStyle.ICON_DP)));
            }
            LinearLayout.LayoutParams replayParams = PlayerNavigationStyle.layout(this, false, 0, 4);
            navActions.addView(replayButton, replayParams);

            nextEpisodeButton = createNextEpisodeNavigationButton();
            LinearLayout.LayoutParams nextParams = PlayerNavigationStyle.layout(this, false, 0, 4);
            navActions.addView(nextEpisodeButton, nextParams);
        }
        updateNextEpisodeButton();
        (television ? topBar : phoneIdentity).addView(navActions, new LinearLayout.LayoutParams(-2, -2));
        if (television) {
            ImageView brandMark = new ImageView(this);
            brandMark.setImageResource(R.drawable.auras_orbit_mark);
            brandMark.setContentDescription("Auras Orbit");
            brandMark.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams brandMarkParams =
                    new LinearLayout.LayoutParams(dp(32), dp(32));
            brandMarkParams.leftMargin = dp(8);
            topBar.addView(brandMark, brandMarkParams);

            titleView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            titleView.setMaxLines(2);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleView.setShadowLayer(dp(4), 0, dp(2), Color.BLACK);
            episodeView.setVisibility(View.GONE);

            FrameLayout titleSlot = new FrameLayout(this);
            titleSlot.setClipChildren(false);
            titleSlot.setClipToPadding(false);
            mediaLogoView = new ImageView(this);
            mediaLogoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mediaLogoView.setContentDescription("Media logo");
            FrameLayout.LayoutParams logoParams = new FrameLayout.LayoutParams(
                    -1, -1, Gravity.END | Gravity.CENTER_VERTICAL);
            titleSlot.addView(mediaLogoView, logoParams);
            FrameLayout.LayoutParams fallbackParams = new FrameLayout.LayoutParams(
                    -1, -2, Gravity.END | Gravity.CENTER_VERTICAL);
            titleSlot.addView(titleBlock, fallbackParams);

            topBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            int titleSlotWidth = Math.min(dp(220),
                    Math.max(dp(180), getResources().getDisplayMetrics().widthPixels * 22 / 100));
            topBar.addView(titleSlot,
                    new LinearLayout.LayoutParams(titleSlotWidth, dp(44)));
        } else {
            View divider = new View(this);
            divider.setBackgroundColor(0x90FFFFFF);
            phoneIdentity.addView(divider, new LinearLayout.LayoutParams(dp(1), dp(32)));
            phoneBrandMark = new ImageView(this);
            phoneBrandMark.setImageResource(R.drawable.auras_orbit_mark);
            phoneBrandMark.setContentDescription("Auras Orbit");
            phoneBrandMark.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams phoneBrandMarkParams =
                    new LinearLayout.LayoutParams(dp(42), dp(42));
            phoneBrandMarkParams.leftMargin = dp(8);
            phoneBrandMarkParams.rightMargin = dp(8);
            phoneIdentity.addView(phoneBrandMark, phoneBrandMarkParams);
            titleView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            episodeView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            titleView.setMaxLines(1);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            episodeView.setMaxLines(1);
            episodeView.setEllipsize(TextUtils.TruncateAt.END);
            phoneIdentity.addView(titleBlock, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        if (!television) {
            topActions = new LinearLayout(this);
            topActions.setGravity(Gravity.CENTER_VERTICAL);
            topActions.setOrientation(LinearLayout.HORIZONTAL);
            topActions.addView(createSourcesButton(), playerActionLayoutParams(2));
            topActions.addView(createCaptionsButton(), playerIconLayoutParams(2));
            topActions.addView(createTracksButton(), playerIconLayoutParams(2));
            phonePlaybackSpeedButton = button(currentPlaybackSpeedLabel(), v -> {
                cyclePlaybackSpeed();
                setControlsVisible(true);
            });
            phonePlaybackSpeedButton.setTag("player_phone_speed");
            stylePlayerActionButton(phonePlaybackSpeedButton);
            PhonePlayerChrome.styleAction(phonePlaybackSpeedButton, false, 6);
            phonePlaybackSpeedButton.setMinWidth(Math.max(dp(48), (int)Math.ceil(phonePlaybackSpeedButton.getPaint().measureText("0.75×"))+dp(12)));
            updatePhonePlaybackSpeedButton();
            topActions.addView(phonePlaybackSpeedButton, playerActionLayoutParams(2));
            phoneScreenFitButton = button(screenFitLabel(), v -> {
                cycleScreenFit();
                setControlsVisible(true);
            });
            phoneScreenFitButton.setTag("player_phone_screen_fit");
            stylePlayerActionButton(phoneScreenFitButton);
            PhonePlayerChrome.styleAction(phoneScreenFitButton, false, 14);
            updatePhoneScreenFitButton();
            topActions.addView(phoneScreenFitButton, playerIconLayoutParams(2));
            LinearLayout.LayoutParams subtitleDelayParams =
                    new LinearLayout.LayoutParams(-2, dp(48));
            subtitleDelayParams.leftMargin = dp(2);
            subtitleDelayParams.rightMargin = dp(2);
            topActions.addView(createPhoneSubtitleDelayControls(), subtitleDelayParams);
            if (isPipAvailableForThisPlayer()) {
                pictureInPictureButton = button("", v -> enterPictureInPictureFromControl());
                PhonePlayerChrome.actionIcon(pictureInPictureButton, "pip", Color.WHITE);
                pictureInPictureButton.setContentDescription("Enter picture-in-picture");
                stylePlayerIconButton(pictureInPictureButton);
                stylePhonePictureInPictureButton(pictureInPictureButton);
                pictureInPictureButton.setPadding(dp(14), 0, dp(14), 0);
                androidx.appcompat.widget.TooltipCompat.setTooltipText(pictureInPictureButton, "Picture-in-picture");
                topActions.addView(pictureInPictureButton, playerIconLayoutParams(2));
            }
            android.widget.HorizontalScrollView tools = new android.widget.HorizontalScrollView(this);
            tools.setHorizontalScrollBarEnabled(false);
            tools.setOverScrollMode(View.OVER_SCROLL_NEVER);
            tools.addView(topActions, new android.widget.HorizontalScrollView.LayoutParams(-2, -1));
            topBar.addView(tools, new LinearLayout.LayoutParams(-1, dp(48)));
        }

        infoView = text(sourceCaption(currentSource), television ? 13 : 11, MUTED, false);
        FrameLayout.LayoutParams infoParams = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.START);
        infoParams.setMarginStart(dp(24));
        infoParams.bottomMargin = dp(100);
        root.addView(infoView, infoParams);

        if (television) {
            televisionMetadataBlock = new LinearLayout(this);
            televisionMetadataBlock.setOrientation(LinearLayout.VERTICAL);
            televisionMetadataBlock.setGravity(Gravity.START);
            televisionMetadataBlock.setClipChildren(false);
            televisionMetadataBlock.setClipToPadding(false);

            View topRule = new View(this);
            topRule.setBackgroundColor(TEAL);
            televisionMetadataBlock.addView(topRule,
                    new LinearLayout.LayoutParams(-1, dp(2)));

            televisionFactsView = text("", 16, TEXT, true);
            televisionFactsView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            televisionFactsView.setSingleLine(true);
            televisionFactsView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            televisionFactsView.setShadowLayer(dp(4), 0, dp(2), Color.BLACK);
            televisionFactsView.setPadding(0, dp(7), 0, dp(7));
            televisionMetadataBlock.addView(televisionFactsView,
                    new LinearLayout.LayoutParams(-1, -2));

            View bottomRule = new View(this);
            bottomRule.setBackgroundColor(TEAL);
            televisionMetadataBlock.addView(bottomRule,
                    new LinearLayout.LayoutParams(-1, dp(2)));

            televisionSynopsisView = text("", 16, TEXT, false);
            televisionSynopsisView.setGravity(Gravity.START | Gravity.TOP);
            televisionSynopsisView.setMaxLines(4);
            televisionSynopsisView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            televisionSynopsisView.setShadowLayer(dp(4), 0, dp(2), Color.BLACK);
            LinearLayout.LayoutParams synopsisParams =
                    new LinearLayout.LayoutParams(-1, -2);
            synopsisParams.topMargin = dp(8);
            televisionMetadataBlock.addView(televisionSynopsisView, synopsisParams);

            int metadataWidth = Math.min(dp(760),
                    getResources().getDisplayMetrics().widthPixels * 62 / 100);
            FrameLayout.LayoutParams metadataParams = new FrameLayout.LayoutParams(
                    metadataWidth, -2, Gravity.BOTTOM | Gravity.START);
            metadataParams.setMarginStart(dp(44));
            metadataParams.bottomMargin = dp(152);
            root.addView(televisionMetadataBlock, metadataParams);
            televisionMetadataBlock.setVisibility(View.GONE);
        }

        if (!television) {
            centerControls = new LinearLayout(this);
            centerControls.setGravity(Gravity.CENTER);
            centerControls.setOrientation(LinearLayout.HORIZONTAL);
            centerControls.setClipChildren(false);
            centerControls.setClipToPadding(false);
            centerControls.setTranslationX(0f);
            FrameLayout.LayoutParams centerParams = new FrameLayout.LayoutParams(
                    -2, -2, Gravity.CENTER);
            root.addView(centerControls, centerParams);
            Button rewindButton = new PhonePlayerChrome.TransportButton(this, "rewind");
            rewindButton.setOnClickListener(v -> seekBy(-10_000L));
            Button forwardButton = new PhonePlayerChrome.TransportButton(this, "forward");
            forwardButton.setOnClickListener(v -> seekBy(10_000L));
            int sideTransportSize = 52;
            styleTransportButton(rewindButton, sideTransportSize, false);
            styleTransportButton(forwardButton, sideTransportSize, false);
            setSkipTransportLabel(rewindButton, "↶", "Rewind 10 seconds");
            setSkipTransportLabel(forwardButton, "↷", "Forward 10 seconds");
            centerControls.addView(rewindButton, fixedTransportLayout(sideTransportSize, 32));
            playPauseButton = new PhonePlayerChrome.TransportButton(this, "play");
            playPauseButton.setOnClickListener(v -> togglePlayPause());
            styleTransportButton(playPauseButton, 64, true);
            centerControls.addView(playPauseButton,
                    new LinearLayout.LayoutParams(dp(64), dp(64)));
            centerControls.addView(forwardButton, fixedTransportLayout(sideTransportSize, 32));
        } else {
            playPauseButton = button("Ⅱ", v -> togglePlayPause());
            styleTransportButton(playPauseButton, 28, true);
            playPauseButton.setTextSize(20);
            playPauseButton.setTranslationX(dp(0));
            playPauseButton.setTranslationY(-dp(1));
            playPauseButton.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            playPauseButton.setBackgroundColor(Color.TRANSPARENT);
            playPauseButton.setTextColor(TEXT);
            playPauseButton.setOnFocusChangeListener((view, focused) -> {
                view.setBackgroundColor(Color.TRANSPARENT);
                playPauseButton.setTextColor(focused ? TEAL : TEXT);
            });
            playPauseButton.setId(View.generateViewId());
        }
        updatePlayPauseButton(false);

        promptButton = button("", v -> activatePrompt());
        stylePlaybackPromptButton(promptButton);
        promptButton.setVisibility(View.GONE);
        FrameLayout.LayoutParams promptParams = new FrameLayout.LayoutParams(-2, dp(48),
                Gravity.END | Gravity.BOTTOM);
        promptParams.setMarginEnd(dp(24));
        promptParams.bottomMargin = dp(108);
        root.addView(promptButton, promptParams);

        statusView = text("", 14, TEXT, true);
        statusView.setGravity(Gravity.CENTER);
        statusView.setBackground(roundRect(0xCC11181D, dp(8)));
        statusView.setPadding(dp(18), dp(13), dp(18), dp(13));
        statusView.setVisibility(View.GONE);
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        root.addView(statusView, statusParams);

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(22), dp(8), dp(22), dp(television ? 17 : 8));
        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(bottomBar, bottomParams);
        if (!television) {
            seekPreviewBlock = new PhonePlayerChrome.SeekPreview(this);
            seekPreviewBlock.setVisibility(View.GONE);
            seekTargetTimeView = seekPreviewBlock.time;
            seekPreviewFrameView = seekPreviewBlock.frame;
            bottomBar.addView(seekPreviewBlock, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout times = new LinearLayout(this);
        times.setGravity(Gravity.CENTER_VERTICAL);
        currentTimeView = text("0:00", television ? 9 : 12, MUTED, false);
        durationView = text("--:--", television ? 9 : 12, MUTED, false);
        seekBar = new SeekBar(this);
        seekBar.setMax(10_000);
        seekBar.setProgressTintList(android.content.res.ColorStateList.valueOf(TEAL));
        seekBar.setThumbTintList(android.content.res.ColorStateList.valueOf(TEAL));
        seekBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xA0FFFFFF));
        seekBar.setContentDescription("Playback timeline");
        if (television) {
            // The TV remote uses Play/Pause as the transport focus stop. The timeline
            // remains accessible, while Left/Right seek from the focused Play/Pause control.
            seekBar.setFocusable(false);
        }
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && !television) updateSeekPreviewTarget(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                main.removeCallbacks(hideControlsTask);
                if (!television && seekPreviewBlock != null) {
                    seekPreviewBlock.setVisibility(View.VISIBLE);
                    updateSeekPreviewTarget(bar.getProgress());
                }
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (player != null && player.getDuration() > 0L) {
                    player.seekTo((long) (player.getDuration() * (bar.getProgress() / 10_000d)));
                    saveProgress();
                    sendObserverProgress();
                }
                seeking = false;
                finishSeekPreviewScrub();
                updateTimeAndPrompts();
                scheduleTimelineRefresh();
                scheduleControlsHide();
            }
        });
        seekBar.setId(View.generateViewId());
        if (television) {
            LinearLayout timeline = new LinearLayout(this);
            timeline.setOrientation(LinearLayout.VERTICAL);

            LinearLayout timerRow = new LinearLayout(this);
            timerRow.setOrientation(LinearLayout.HORIZONTAL);
            timerRow.setGravity(Gravity.BOTTOM);
            int playControlWidth = dp(28);
            int playControlGap = dp(8);
            timerRow.setPadding(playControlWidth + playControlGap, 0,
                    seekBar.getPaddingRight(), 0);
            timerRow.setTranslationY(dp(10));
            currentTimeView.setGravity(Gravity.START | Gravity.BOTTOM);
            durationView.setGravity(Gravity.END | Gravity.BOTTOM);
            timerRow.addView(currentTimeView,
                    new LinearLayout.LayoutParams(dp(48), dp(16)));
            timerRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            timerRow.addView(durationView,
                    new LinearLayout.LayoutParams(dp(48), dp(16)));
            timeline.addView(timerRow, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout seekBarRow = new LinearLayout(this);
            seekBarRow.setOrientation(LinearLayout.HORIZONTAL);
            seekBarRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams playPauseParams = new LinearLayout.LayoutParams(
                    playControlWidth, dp(40));
            playPauseParams.rightMargin = playControlGap;
            seekBarRow.addView(playPauseButton, playPauseParams);
            LinearLayout.LayoutParams seekBarParams = new LinearLayout.LayoutParams(
                    0, dp(40), 1f);
            seekBarParams.leftMargin = -seekBar.getPaddingLeft();
            seekBarRow.addView(seekBar, seekBarParams);
            timeline.addView(seekBarRow, new LinearLayout.LayoutParams(-1, -2));
            bottomBar.addView(timeline, new LinearLayout.LayoutParams(-1, -2));
        } else {
            currentTimeView.setTextColor(TEXT);
            durationView.setTextColor(TEXT);
            times.addView(currentTimeView, new LinearLayout.LayoutParams(-2, dp(48)));
            times.addView(seekBar, new LinearLayout.LayoutParams(0, dp(48), 1f));
            times.addView(durationView, new LinearLayout.LayoutParams(-2, dp(48)));
            currentTimeView.setGravity(Gravity.CENTER_VERTICAL);
            durationView.setGravity(Gravity.CENTER_VERTICAL);
            bottomBar.addView(times, new LinearLayout.LayoutParams(-1, dp(48)));
            seekPreviewBlock.bind(seekBar);
        }
        Button televisionSourcesButton = null;
        if (television) {
            bottomActions = new LinearLayout(this);
            bottomActions.setOrientation(LinearLayout.HORIZONTAL);
            bottomActions.setGravity(Gravity.CENTER_VERTICAL);
            bottomActions.setPadding(0, dp(4), 0, 0);
            LinearLayout episodeBlock = new LinearLayout(this);
            episodeBlock.setOrientation(LinearLayout.VERTICAL);
            bottomEpisodeView = text(episodeCaption(), 9, TEXT, true);
            bottomEpisodeView.setVisibility(View.GONE);
            bottomSourceView = text(providerCaption(currentSource), 9, MUTED, false);
            episodeBlock.addView(bottomEpisodeView);
            episodeBlock.addView(bottomSourceView, marginParams(-2, -2, 0, dp(2), 0, 0));
            bottomActions.addView(episodeBlock, new LinearLayout.LayoutParams(0, -2, 1f));
            LinearLayout centeredActions = new LinearLayout(this);
            centeredActions.setOrientation(LinearLayout.HORIZONTAL);
            centeredActions.setGravity(Gravity.CENTER_VERTICAL);
            televisionSourcesButton = createSourcesButton();
            televisionSourcesButton.setId(View.generateViewId());
            centeredActions.addView(televisionSourcesButton, playerActionLayoutParams(3));
            centeredActions.addView(createCaptionsButton(), playerActionLayoutParams(3));
            centeredActions.addView(createTracksButton(), playerActionLayoutParams(3));
            televisionSpeedButton = button(getString(R.string.player_speed_value,
                    currentPlaybackSpeedLabel()),
                    v -> cycleTelevisionPlaybackSpeed());
            stylePlayerActionButton(televisionSpeedButton);
            updateTelevisionSpeedButton();
            centeredActions.addView(televisionSpeedButton, playerActionLayoutParams(2));
            televisionFitButton = button(screenFitLabel(), v -> cycleTelevisionScreenFit());
            stylePlayerActionButton(televisionFitButton);
            updateTelevisionFitButton();
            centeredActions.addView(televisionFitButton, playerActionLayoutParams(2));
            televisionSubtitleDelayButton = button(televisionSubtitleDelayLabel(),
                    v -> openTelevisionSubtitleDelayDialog());
            stylePlayerActionButton(televisionSubtitleDelayButton);
            updateTelevisionSubtitleDelayButton();
            centeredActions.addView(televisionSubtitleDelayButton, playerActionLayoutParams(2));
            bottomActions.addView(centeredActions, new LinearLayout.LayoutParams(-2, -2));
            bottomActions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            bottomBar.addView(bottomActions, new LinearLayout.LayoutParams(-1, -2));

            playPauseButton.setNextFocusDownId(televisionSourcesButton.getId());
            televisionSourcesButton.setNextFocusUpId(playPauseButton.getId());
        }

        root.setFocusableInTouchMode(true);
        if (television) {
            playerView.setOnClickListener(v -> {
                if (!controlsVisible) setControlsVisible(true);
                else togglePlayPause();
            });
            root.setOnClickListener(v -> {
                if (!controlsVisible) setControlsVisible(true);
            });
        } else {
            playerView.setOnClickListener(v -> {
                if (!controlsVisible) setControlsVisible(true);
                else togglePlayPause();
            });
            phonePlayerGestureDetector = new GestureDetector(this,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override public boolean onDown(MotionEvent event) { return true; }
                        @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                            if (playerView == null) return false;
                            // Side zones belong to seeking. A delayed or isolated side tap
                            // may reveal controls, but must never resume paused playback.
                            float width = playerView.getWidth();
                            if (width > 0f && (event.getX() < width * 0.35f
                                    || event.getX() >= width * 0.65f)) {
                                setControlsVisible(true);
                                return true;
                            }
                            return playerView.performClick();
                        }
                        @Override public boolean onDoubleTap(MotionEvent event) {
                            float width = playerView == null ? 0f : playerView.getWidth();
                            if (width <= 0f) return true;
                            if (event.getX() < width * 0.35f) seekBy(-10_000L);
                            else if (event.getX() >= width * 0.65f) seekBy(10_000L);
                            return true;
                        }
                    });
            phonePlayerGestureDetector.setIsLongpressEnabled(false);
            attachPhonePlayerTouchListener();
        }
        setContentView(root);
        updatePictureInPictureParams();
        updateTitleAndEpisode();
        setControlsVisible(true);
        if (television) {
            playPauseButton.setFocusableInTouchMode(true);
            playPauseButton.requestFocus();
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachPhonePlayerTouchListener() {
        playerView.setOnTouchListener((view, event) -> {
            if (phonePlayerGestureDetector == null) return false;
            // Own the entire gesture, including UP events which GestureDetector
            // may leave unhandled while waiting to confirm a single tap.
            // Falling through to PlayerView can perform a second click and
            // resume a paused video during a seek gesture.
            phonePlayerGestureDetector.onTouchEvent(event);
            return true;
        });
    }

    private void applySavedSubtitleStyle() {
        if (playerView == null || request == null) return;
        SubtitlePreferences.Style style = SubtitlePreferences.style(this, request.profileId);
        androidx.media3.ui.SubtitleView subtitleView = playerView.getSubtitleView();
        if (subtitleView == null) return;
        subtitleView.setStyle(new CaptionStyleCompat(style.foregroundColor, style.backgroundColor,
                Color.TRANSPARENT, style.edgeType, style.edgeColor, Typeface.DEFAULT));
        subtitleView.setFractionalTextSize(0.0533f * style.textScalePercent / 100f);
    }

    private void buildPlayer() {
        trackSelector = new DefaultTrackSelector(this);
        player = new ExoPlayer.Builder(this)
                .setTrackSelector(trackSelector)
                // A shared player can switch to torrent sources with a 120s read timeout.
                .setStuckBufferingDetectionTimeoutMs(PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS)
                .setStuckPlayingDetectionTimeoutMs(PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS)
                .build();
        playerView.setPlayer(player);
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onLoadStarted(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData, int retryCount) {
                if (mediaLoadData == null
                        || (mediaLoadData.dataType != C.DATA_TYPE_MEDIA
                                && mediaLoadData.dataType != C.DATA_TYPE_MANIFEST)
                        || firstStreamLoadCompleted || firstStreamLoadTrace != null) {
                    return;
                }
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage
                        .PLAYER_FIRST_STREAM_LOAD_STARTED);
                firstStreamLoadTrace = OrbitStartupDiagnostics.beginAsync(
                        OrbitStartupDiagnostics.AsyncStage.PLAYER_FIRST_STREAM_LOAD);
            }

            @Override public void onLoadCompleted(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData) {
                if (mediaLoadData != null
                        && (mediaLoadData.dataType == C.DATA_TYPE_MEDIA
                                || mediaLoadData.dataType == C.DATA_TYPE_MANIFEST)) {
                    finishFirstStreamLoadTrace(OrbitStartupDiagnostics.InstantStage
                            .PLAYER_FIRST_STREAM_LOAD_COMPLETED);
                }
            }

            @Override public void onLoadCanceled(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData) {
                if (mediaLoadData != null
                        && (mediaLoadData.dataType == C.DATA_TYPE_MEDIA
                                || mediaLoadData.dataType == C.DATA_TYPE_MANIFEST)) {
                    finishFirstStreamLoadTrace(OrbitStartupDiagnostics.InstantStage
                            .PLAYER_FIRST_STREAM_LOAD_CANCELLED);
                }
            }

            @Override public void onLoadError(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData, IOException error,
                    boolean wasCanceled) {
                if (!wasCanceled && isCurrentAttemptEvent(eventTime)
                        && mediaLoadData != null && (mediaLoadData.dataType == C.DATA_TYPE_MEDIA
                                || mediaLoadData.dataType == C.DATA_TYPE_MANIFEST)) {
                    logSourceAttempt("load_error", PlaybackRecoveryPolicy.httpStatus(error));
                }
                if (mediaLoadData != null
                        && (mediaLoadData.dataType == C.DATA_TYPE_MEDIA
                                || mediaLoadData.dataType == C.DATA_TYPE_MANIFEST)) {
                    finishFirstStreamLoadTrace(wasCanceled
                            ? OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_CANCELLED
                            : OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_FAILED);
                }
            }

            @Override public void onVideoDecoderInitialized(AnalyticsListener.EventTime eventTime,
                    String decoderName, long initializedTimestampMs, long initializationDurationMs) {
                if (firstVideoDecoderInitializedMarked) return;
                firstVideoDecoderInitializedMarked = true;
                OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage
                        .PLAYER_VIDEO_DECODER_INITIALIZED);
                OrbitStartupDiagnostics.setCounter(OrbitStartupDiagnostics.CounterStage
                        .PLAYER_VIDEO_DECODER_INITIALIZATION_MS, initializationDurationMs);
            }

            @Override public void onRenderedFirstFrame(AnalyticsListener.EventTime eventTime,
                    Object output, long renderTimeMs) {
                if (!sourceAttemptFrameLogged && isCurrentAttemptEvent(eventTime)) {
                    sourceAttemptFrameLogged = true;
                    logSourceAttempt("first_frame", 0);
                }
                OrbitStartupDiagnostics.AsyncToken token = firstRenderedFrameTrace;
                firstRenderedFrameTrace = null;
                if (token != null) token.finish();
            }
        });
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_BUFFERING) {
                    cancelNextLinkPreload();
                    showStatus(PlaybackStatusMessages.sourceLoadingMessage(retryingSourceFailureMessage));
                } else if (playbackState == Player.STATE_READY) {
                    if (resumeSourceBindingActive && currentSource != null) {
                        MediaItem readyItem = player == null ? null : player.getCurrentMediaItem();
                        if (readyItem != null && currentSource.id.equals(readyItem.mediaId)) {
                            updateResumeSourceBindingFromReady(currentSource);
                        }
                    }
                    if (!firstMediaReadyMarked) {
                        firstMediaReadyMarked = true;
                        OrbitStartupDiagnostics.mark(
                                OrbitStartupDiagnostics.InstantStage.PLAYER_MEDIA_READY);
                    }
                    if (!sourceAttemptReadyLogged && isPlayerErrorForCurrentSource()) {
                        sourceAttemptReadyLogged = true;
                        logSourceAttempt("ready", 0);
                    }
                    pendingSourceFailureMessage = null;
                    retryingSourceFailureMessage = null;
                    hideStatus();
                    if (currentSource != null) failedSourceIds.remove(currentSource.id);
                    applyPendingAudioTrackSelection(true);
                    if (!observerReadyForCurrentItem) {
                        observerReadyForCurrentItem = true;
                        notifyObserverReady();
                    }
                    if (!pendingSubtitleId.isEmpty()) selectSubtitleAfterLoad(pendingSubtitleId);
                    else applySubtitleDefaultsIfNeeded();
                    if (skipSegmentLookupWaitingForDuration) requestDiscoveredSkipSegments();
                    updateTimeAndPrompts();
                    scheduleTimelineRefresh();
                } else if (playbackState == Player.STATE_ENDED) {
                    handlePlayerEndedStateChanged();
                }
            }
            @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                if (!television) updatePlayPauseButton(playWhenReady);
            }
            @Override public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayPauseButton(isPlaying);
                updateTelevisionMetadataVisibility();
                updatePictureInPictureParams();
                if (isPlaying) {
                    hideStatus();
                    if (!startedForCurrentItem) {
                        startedForCurrentItem = true;
                        notifyObserverStarted();
                    }
                    updateTimeAndPrompts();
                    scheduleTimelineRefresh();
                    scheduleControlsHide();
                } else {
                    main.removeCallbacks(timelineRefreshTask);
                    if (!currentEpisodeCompletionRecorded) {
                        saveProgress();
                        sendObserverProgress();
                    }
                    // PiP has its own system transport controls. Showing the full Orbit overlay
                    // after the system Pause action leaves those controls painted over the video.
                    setControlsVisible(!isActuallyInPictureInPicture());
                }
            }
            @Override public void onPlayerError(PlaybackException error) {
                if (!isPlayerErrorForCurrentSource()) return;
                if (playerErrorHandledForCurrentLoad) return;
                playerErrorHandledForCurrentLoad = true;
                logSourceAttempt("terminal_error", error.errorCode);
                if (currentSource != null) {
                    String ownerDigest = currentSource.playbackOwner == null ? ""
                            : currentSource.playbackOwner.provider.registeredPluginArchiveSha256();
                    String hookDigest = currentSource.cs3PlaybackHooks == null ? ""
                            : currentSource.cs3PlaybackHooks.registeredPluginArchiveSha256();
                    android.util.Log.i("OrbitCS3Provenance", "playback_error=" + error.errorCode
                            + " registered_archive_sha256="
                            + PlaybackArtifactProvenance.resolve(ownerDigest, hookDigest));
                }
                cancelNextLinkPreload();
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
                        && recoverBehindLiveWindow()) return;
                if (!selectedExternalAudioTrackId.isEmpty()) {
                    // An optional external audio file must never strand an otherwise playable video.
                    boolean playWhenReady = player != null && player.getPlayWhenReady();
                    long resumePositionMs = safeCurrentPositionForSourceChange();
                    selectedExternalAudioTrackId = "";
                    externalAudioTrackGroup = null;
                    pendingExternalAudioTrackSelection = false;
                    pendingNativeAudioTrackSelection = false;
                    pendingNativeAudioGroupId = "";
                    pendingNativeAudioTrackIndex = -1;
                    resetAudioSelectionOverrides();
                    showStatus("External audio is unavailable; continuing with video audio.");
                    loadSource(currentSource, resumePositionMs, playWhenReady);
                    return;
                }
                if (nativeAudioTrackSelected) {
                    nativeAudioTrackSelected = false;
                    pendingNativeAudioTrackSelection = false;
                    pendingNativeAudioGroupId = "";
                    pendingNativeAudioTrackIndex = -1;
                    resetAudioSelectionOverrides();
                    showStatus("The selected audio track is unavailable; continuing with the default audio.");
                    loadSource(currentSource, Math.max(0L, player.getCurrentPosition()), true);
                    return;
                }
                if (subtitlesEnabled || !pendingSubtitleId.isEmpty()) {
                    selectedSubtitleId = "";
                    pendingSubtitleId = "";
                    subtitlesEnabled = false;
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                    updateCaptionsButton();
                    showStatus("The selected subtitles are unavailable; continuing without subtitles.");
                    loadSource(currentSource, Math.max(0L, player.getCurrentPosition()), true);
                    return;
                }
                if (scheduleLiveNetworkRetry(error)) return;
                if (currentSource != null && currentSource.playbackOwner != null
                        && isExpiredProviderResponse(error)) {
                    expiredUnifiedOwners.add(currentSource.playbackOwner.provider);
                }
                long resumePositionMs = safeCurrentPositionForSourceChange();
                saveProgress();
                hideStatus();
                failCurrentSource(resumePositionMs,
                        PlaybackStatusMessages.sourceFailureMessage(error.errorCode));
            }
            @Override public void onTracksChanged(Tracks tracks) {
                applyPendingAudioTrackSelection(false);
                if (!pendingSubtitleId.isEmpty() && player.getPlaybackState() == Player.STATE_READY) {
                    selectSubtitleAfterLoad(pendingSubtitleId);
                } else if (player.getPlaybackState() == Player.STATE_READY) applySubtitleDefaultsIfNeeded();
                if (currentSource != null) refreshSubtitleRows(currentSource);
            }
        });
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
    }

    private boolean isLivePlayback() {
        if (request == null) return false;
        if ("LIVE".equalsIgnoreCase(request.media.mediaType)) return true;
        try {
            return player != null && player.isCurrentMediaItemLive();
        } catch (RuntimeException unavailableTimeline) {
            return false;
        }
    }

    private String liveRecoveryItemKey() {
        if (request == null) return "";
        return request.media.stableId + "\n" + request.episode.id;
    }

    private void resetLiveRecoveryContext(PlaybackRequest.Source source) {
        String sourceId = source == null ? "" : source.id;
        String itemKey = liveRecoveryItemKey();
        if (sourceId.equals(liveRecoverySourceId) && itemKey.equals(liveRecoveryItemKey)) return;
        liveRecoverySourceId = sourceId;
        liveRecoveryItemKey = itemKey;
        liveNetworkRetryAttempts = 0;
        liveWindowRecoveryAttempts = 0;
    }

    private boolean recoverBehindLiveWindow() {
        if (player == null || currentSource == null
                || !LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(
                        isLivePlayback(), liveWindowRecoveryAttempts)) return false;
        liveWindowRecoveryAttempts++;
        cancelLiveNetworkRetry();
        retryingSourceFailureMessage = "Rejoining the live broadcast…";
        showStatus(PlaybackStatusMessages.sourceLoadingMessage(retryingSourceFailureMessage));
        setControlsVisible(true);
        try {
            player.seekToDefaultPosition();
            playerErrorHandledForCurrentLoad = false;
            player.prepare();
            return true;
        } catch (RuntimeException recoveryFailure) {
            playerErrorHandledForCurrentLoad = true;
            retryingSourceFailureMessage = null;
            return false;
        }
    }

    private boolean scheduleLiveNetworkRetry(PlaybackException error) {
        if (player == null || currentSource == null || request == null
                || !LiveNetworkRecoveryPolicy.shouldRetry(isLivePlayback(),
                        liveNetworkRetryAttempts, error)) return false;
        cancelLiveNetworkRetry();
        int retryNumber = ++liveNetworkRetryAttempts;
        int generation = ++liveRetryGeneration;
        String sourceId = currentSource.id;
        String itemKey = liveRecoveryItemKey();
        long resumePositionMs = safeCurrentPositionForSourceChange();
        long delayMs = LiveNetworkRecoveryPolicy.delayBeforeRetryMs(retryNumber);
        saveProgress();
        retryingSourceFailureMessage = "Retrying the live stream source…";
        showStatus("Live stream interrupted. Retrying this source (" + retryNumber + "/"
                + LiveNetworkRecoveryPolicy.MAX_RETRIES + ") in " + (delayMs / 1000L) + " seconds…");
        setControlsVisible(true);
        pendingLiveRetrySourceId = sourceId;
        pendingLiveRetryItemKey = itemKey;
        pendingLiveRetryPositionMs = resumePositionMs;
        liveRetryReady = false;
        Runnable retry = () -> {
            if (generation != liveRetryGeneration) return;
            liveRetryTask = null;
            if (!isLiveRetryContextCurrent(sourceId, itemKey)) {
                cancelLiveNetworkRetry();
                return;
            }
            liveRetryReady = true;
            if (activityResumed) runPendingLiveNetworkRetry(generation);
        };
        liveRetryTask = retry;
        main.postDelayed(retry, delayMs);
        return true;
    }

    private boolean isLiveRetryContextCurrent(String sourceId, String itemKey) {
        return request != null && currentSource != null && !isFinishing() && !isDestroyed()
                && TextUtils.equals(sourceId, currentSource.id)
                && TextUtils.equals(itemKey, liveRecoveryItemKey()) && isLivePlayback();
    }

    private void runPendingLiveNetworkRetry(int generation) {
        if (generation != liveRetryGeneration || !liveRetryReady) return;
        String sourceId = pendingLiveRetrySourceId;
        String itemKey = pendingLiveRetryItemKey;
        if (!isLiveRetryContextCurrent(sourceId, itemKey)) {
            cancelLiveNetworkRetry();
            return;
        }
        if (!activityResumed) return;
        PlaybackRequest.Source source = currentSource;
        long resumePositionMs = pendingLiveRetryPositionMs;
        boolean playWhenReady = player != null && player.getPlayWhenReady();
        liveRetryReady = false;
        pendingLiveRetrySourceId = "";
        pendingLiveRetryItemKey = "";
        pendingLiveRetryPositionMs = 0L;
        retryingSourceFailureMessage = "Retrying the live stream source…";
        loadSource(source, resumePositionMs, playWhenReady);
    }

    private void cancelLiveNetworkRetry() {
        liveRetryGeneration++;
        if (liveRetryTask != null) main.removeCallbacks(liveRetryTask);
        liveRetryTask = null;
        liveRetryReady = false;
        pendingLiveRetrySourceId = "";
        pendingLiveRetryItemKey = "";
        pendingLiveRetryPositionMs = 0L;
    }

    // Numeric, session-local diagnostics: never log URLs, provider payloads or headers.
    private void logSourceAttempt(String event, int code) {
        if (sourceAttemptStartedMs == 0) return;
        android.util.Log.i("OrbitSourceRecovery", "attempt=" + sourceAttemptSequence
                + " event=" + event + " elapsed_ms="
                + Math.max(0L, SystemClock.elapsedRealtime() - sourceAttemptStartedMs)
                + " code=" + code);
    }

    private boolean isCurrentAttemptEvent(AnalyticsListener.EventTime eventTime) {
        if (currentSource == null || eventTime == null || eventTime.timeline.isEmpty()
                || eventTime.windowIndex < 0 || eventTime.windowIndex >= eventTime.timeline.getWindowCount()
                || eventTime.realtimeMs < sourceAttemptStartedMs) {
            return false;
        }
        return currentSource.id.equals(eventTime.timeline.getWindow(eventTime.windowIndex,
                new androidx.media3.common.Timeline.Window()).mediaItem.mediaId);
    }

    private void loadSource(PlaybackRequest.Source source, long resumePositionMs, boolean playWhenReady) {
        if (player == null || source == null) return;
        if (activeProviderTorrentFetch != null) {
            activeProviderTorrentFetch.cancel();
            activeProviderTorrentFetch = null;
        }
        releasePreviousTorrentHandoffs(source);
        if (OrbitTorrentEngine.isCurrentOrbitStreamUri(source.uri)) {
            retainTorrentReleaseSource(source);
            torrentSessionReleased = false;
            torrentSessionCleanupAttempted = false;
        }
        if (source.uri.regionMatches(true, 0, "magnet:", 0, "magnet:".length())
                || ("application/x-bittorrent".equalsIgnoreCase(source.mimeType)
                    && !isLoopbackTorrentStreamUrl(source.uri))) {
            resolveProviderTorrentSource(source, resumePositionMs, playWhenReady);
            return;
        }
        if (activeProviderTorrentSession != null
                && !source.id.equals(activeProviderTorrentSourceId)) {
            releaseProviderTorrentSession();
        }
        sourceAttemptStartedMs = SystemClock.elapsedRealtime();
        sourceAttemptSequence++;
        sourceAttemptReadyLogged = false;
        sourceAttemptFrameLogged = false;
        logSourceAttempt("prepare", 0);
        if (source.playbackOwner != null) {
            ResolvedProviderTarget owner = source.playbackOwner;
            try {
                OrbitApplication app = (OrbitApplication) getApplication();
                if (request == null || !request.profileId.equals(owner.profileId)
                        || !owner.profileId.equals(app.getLocalProfileStore().getActiveProfileId())
                        || !owner.isCurrent()) throw new IllegalStateException("Stale source");
                activeLinkPayload = owner.payloadFor(owner.provider);
                activeLinkProvider = owner.provider;
                activeLinksFromCache = source.fromPlaybackCache;
            } catch (RuntimeException stale) {
                if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
                activeVerifierHooks = null;
                player.stop();
                player.clearMediaItems();
                releaseProviderTorrentSession();
                activeLinkProvider = null;
                activeLinkPayload = null;
                currentSource = source;
                attemptedSourceIds.add(source.id);
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing() && currentSource == source)
                        failCurrentSource(resumePositionMs);
                });
                return;
            }
        }
        resetSeekPreviewForSource();
        cancelLiveNetworkRetry();
        resetLiveRecoveryContext(source);
        playerErrorHandledForCurrentLoad = false;
        sourceFailoverPending = false;
        pendingSourceFailoverPositionMs = 0L;
        attemptedSourceIds.add(source.id);
        Origin selectedOrigin = Origin.parse(source.uri);
        boolean loopbackTorrent = isLoopbackTorrentStreamUrl(source.uri)
                && isValidTorrentAuthHeaders(source.headers)
                && OrbitTorrentEngine.isTrustedStreamRequest(source.uri, source.headers);
        if (selectedOrigin != null && "http".equals(selectedOrigin.scheme)
                && ((!source.headers.isEmpty() && !loopbackTorrent)
                        || (hasCleartextQuery(source.uri) && !loopbackTorrent))) {
            long failoverPositionMs = safeCurrentPositionForSourceChange();
            if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
            activeVerifierHooks = null;
            saveProgress();
            player.stop();
            player.clearMediaItems();
            lastSourceFailed = true;
            itemEndHandled = false;
            observerReadyForCurrentItem = false;
            currentSource = source;
            dialogSource = source;
            selectedSubtitleId = "";
            pendingSubtitleId = "";
            subtitlesEnabled = false;
            updateCaptionsButton();
            infoView.setText(sourceCaption(source));
            showStatus("Orbit cannot use HTTP links with query strings or provider headers. Choose HTTPS or a headerless link without a query.");
            setControlsVisible(true);
            playerErrorHandledForCurrentLoad = true;
            failCurrentSource(failoverPositionMs);
            return;
        }
        lastSourceFailed = false;
        itemEndHandled = false;
        observerReadyForCurrentItem = false;
        boolean sourceChanged = currentSource != source;
        currentSource = source;
        dialogSource = source;
        com.auras.orbit.extensions.IsolatedPlaybackCapability isolatedPlayback = null;
        Map<String, String> isolatedSubtitleUris = new HashMap<>();
        if (source.isolatedPlayback != null
                || com.auras.orbit.extensions.IsolatedPlaybackCapability.isToken(source.uri)) {
            try {
                if (source.isolatedPlayback == null || request == null
                        || !source.isolatedPlayback.belongsTo(request.profileId)
                        || !request.profileId.equals(((OrbitApplication) getApplication())
                                .getLocalProfileStore().getActiveProfileId())
                        || !source.audioTracks.isEmpty()
                        || source.cs3PlaybackHooks != null) throw new IllegalStateException("Invalid isolated source");
                isolatedPlayback = source.isolatedPlayback;
                for (PlaybackRequest.Subtitle subtitle : source.subtitles) {
                    if (!subtitle.headers.isEmpty() || SubtitleFormat.allowedMime(subtitle.mimeType) == null)
                        throw new IllegalStateException("Unsupported isolated subtitle");
                    isolatedSubtitleUris.put(subtitle.uri, isolatedPlayback.subtitleUri(subtitle.uri));
                }
            } catch (RuntimeException denied) {
                player.stop();
                player.clearMediaItems();
                playerErrorHandledForCurrentLoad = true;
                failCurrentSource(resumePositionMs, "The isolated playback permission has expired.");
                return;
            }
        }
        Cs3PlaybackHooks nextVerifierHooks = request == null
                ? null : request.providerHooksFor(source);
        if (activeVerifierHooks != nextVerifierHooks) {
            if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
            activeVerifierHooks = nextVerifierHooks;
            if (activeVerifierHooks != null) activeVerifierHooks.startVerifierJob();
        }
        if (sourceChanged) {
            selectedExternalAudioTrackId = "";
            externalAudioTrackGroup = null;
            pendingExternalAudioTrackSelection = false;
            pendingNativeAudioTrackSelection = false;
            pendingNativeAudioGroupId = "";
            pendingNativeAudioTrackIndex = -1;
            nativeAudioTrackSelected = false;
            resetAudioSelectionOverrides();
            resetVideoSelectionOverrides();
            selectedSubtitleId = "";
            subtitlesEnabled = false;
            automaticSubtitleSelectionApplied = false;
            manualSubtitleChoiceMade = false;
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
            updateCaptionsButton();
        }
        MediaItem.Builder itemBuilder = new MediaItem.Builder()
                .setUri(isolatedPlayback == null ? source.uri : isolatedPlayback.rootUri()).setMediaId(source.id);
        if (!source.mimeType.isEmpty()) itemBuilder.setMimeType(source.mimeType);
        List<MediaItem.SubtitleConfiguration> subtitles = new ArrayList<>();
        for (PlaybackRequest.Subtitle subtitle : source.subtitles) {
            MediaItem.SubtitleConfiguration.Builder subtitleBuilder =
                    new MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(isolatedPlayback == null
                            ? subtitle.uri : isolatedSubtitleUris.get(subtitle.uri)))
                            .setId(subtitle.id).setLabel(subtitle.label).setSelectionFlags(0)
                            .setMimeType(subtitle.mimeType);
            if (!subtitle.language.isEmpty()) subtitleBuilder.setLanguage(subtitle.language);
            subtitles.add(subtitleBuilder.build());
        }
        itemBuilder.setSubtitleConfigurations(subtitles);
        long safePosition = Math.max(0L, resumePositionMs);
        Cs3PlaybackHooks sourceHooks = request == null ? null : request.providerHooksFor(source);
        Interceptor providerInterceptor;
        try {
            providerInterceptor = sourceHooks == null ? null : sourceHooks.videoInterceptor();
        } catch (Throwable providerHookFailure) {
            long failoverPositionMs = safeCurrentPositionForSourceChange();
            if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
            activeVerifierHooks = null;
            saveProgress();
            player.stop();
            player.clearMediaItems();
            lastSourceFailed = true;
            itemEndHandled = false;
            observerReadyForCurrentItem = false;
            currentSource = source;
            dialogSource = source;
            selectedSubtitleId = "";
            pendingSubtitleId = "";
            subtitlesEnabled = false;
            updateCaptionsButton();
            infoView.setText(sourceCaption(source));
            showStatus("This source could not start. Choose another source to try again.");
            setControlsVisible(true);
            playerErrorHandledForCurrentLoad = true;
            failCurrentSource(failoverPositionMs);
            return;
        }
        Map<String, Map<String, String>> subtitleHeadersByResource = subtitleHeadersByResource(source);
        OriginBoundHttpDataSourceFactory httpFactory =
                new OriginBoundHttpDataSourceFactory(source.uri, source.headers,
                        providerInterceptor, subtitleHeadersByResource, subtitleResourceUris(source));
        androidx.media3.datasource.DataSource.Factory dataSources = isolatedPlayback == null
                ? new DefaultDataSource.Factory(this, httpFactory) : isolatedPlayback.dataSourceFactory();
        DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(dataSources);
        // Preserve default retry behavior for live, local, torrent and isolated playback.
        boolean boundedVodRetries = request != null && isolatedPlayback == null
                && !isLoopbackTorrentStreamUrl(source.uri) && selectedOrigin != null
                && ("http".equals(selectedOrigin.scheme) || "https".equals(selectedOrigin.scheme))
                && ("MOVIE".equalsIgnoreCase(request.media.mediaType)
                        || "SERIES".equalsIgnoreCase(request.media.mediaType));
        if (boundedVodRetries) mediaSourceFactory.setLoadErrorHandlingPolicy(new PlaybackRecoveryPolicy());
        mediaSourceFactory.setSubtitleParserFactory(new SubtitleOffsetParserFactory(
                new DefaultSubtitleParserFactory(), () -> subtitleDelayMs,
                subtitleId -> reportUnrecognizedProviderSubtitle(source.id, subtitleId)));
        MediaSource mediaSource;
        try {
            if (isolatedPlayback != null) {
                // The main source and each subtitle have separate enforcing factories.
                itemBuilder.setSubtitleConfigurations(Collections.emptyList());
                MediaItem isolatedItem = itemBuilder.build();
                if ("application/x-mpegurl".equalsIgnoreCase(source.mimeType)) {
                    mediaSource = new androidx.media3.exoplayer.hls.HlsMediaSource.Factory(
                            isolatedPlayback.hlsDataSourceFactory())
                            .setSubtitleParserFactory(new SubtitleOffsetParserFactory(
                                    new DefaultSubtitleParserFactory(), () -> subtitleDelayMs,
                                    subtitleId -> reportUnrecognizedProviderSubtitle(source.id, subtitleId)))
                            .createMediaSource(isolatedItem);
                } else {
                    mediaSource = new androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                            isolatedPlayback.dataSourceFactory()).createMediaSource(isolatedItem);
                }
                if (!subtitles.isEmpty()) {
                    androidx.media3.exoplayer.source.SingleSampleMediaSource.Factory subtitleSources =
                            new androidx.media3.exoplayer.source.SingleSampleMediaSource.Factory(
                                    isolatedPlayback.subtitleDataSourceFactory());
                    MediaSource[] merged = new MediaSource[subtitles.size() + 1];
                    merged[0] = mediaSource;
                    for (int i = 0; i < subtitles.size(); i++)
                        merged[i + 1] = subtitleSources.createMediaSource(subtitles.get(i), C.TIME_UNSET);
                    mediaSource = new MergingMediaSource(merged);
                }
            } else {
                mediaSource = mediaSourceFactory.createMediaSource(itemBuilder.build());
            }
        } catch (RuntimeException unsupportedSource) {
            // Synchronous factory rejection must not strand the old media or recurse through links.
            playerErrorHandledForCurrentLoad = true;
            if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
            activeVerifierHooks = null;
            player.stop();
            player.clearMediaItems();
            failCurrentSource(safePosition, PlaybackStatusMessages.unsupportedMediaSourceMessage());
            return;
        }
        PlaybackRequest.AudioTrack externalAudio = findAudioTrack(source, selectedExternalAudioTrackId);
        if (externalAudio != null && isUnsafeCleartextMediaUri(externalAudio.uri, externalAudio.headers)) {
            selectedExternalAudioTrackId = "";
            externalAudio = null;
            resetAudioSelectionOverrides();
            showStatus("External audio is unavailable; continuing with video audio.");
        }
        if (externalAudio != null) {
            try {
                MediaItem audioItem = new MediaItem.Builder()
                        .setUri(externalAudio.uri)
                        .setMimeType(MimeTypes.AUDIO_UNKNOWN)
                        .setMediaId("orbit-external-audio-" + externalAudio.id)
                        .build();
                OriginBoundHttpDataSourceFactory audioHttpFactory =
                        new OriginBoundHttpDataSourceFactory(externalAudio.uri, externalAudio.headers,
                                providerInterceptor);
                DefaultDataSource.Factory audioDataSources =
                        new DefaultDataSource.Factory(this, audioHttpFactory);
                MediaSource audioMediaSource = new DefaultMediaSourceFactory(audioDataSources)
                        .createMediaSource(audioItem);
                mediaSource = new MergingMediaSource(mediaSource, audioMediaSource);
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = true;
            } catch (RuntimeException invalidAudio) {
                selectedExternalAudioTrackId = "";
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = false;
                resetAudioSelectionOverrides();
                showStatus("External audio is unavailable; continuing with video audio.");
            }
        } else {
            externalAudioTrackGroup = null;
            pendingExternalAudioTrackSelection = false;
        }
        if (firstRenderedFrameTrace == null) {
            firstRenderedFrameTrace = OrbitStartupDiagnostics.beginAsync(
                    OrbitStartupDiagnostics.AsyncStage.PLAYER_FIRST_RENDERED_FRAME);
        }
        player.setMediaSource(mediaSource, safePosition);
        player.prepare();
        if (lifecyclePaused && !isActuallyInPictureInPicture() && !pictureInPictureMode) {
            wasPlayingBeforePause = playWhenReady;
            player.setPlayWhenReady(false);
        } else {
            player.setPlayWhenReady(playWhenReady);
        }
        statusView.setVisibility(View.VISIBLE);
        statusView.setText(PlaybackStatusMessages.sourceLoadingMessage(retryingSourceFailureMessage));
        infoView.setText(sourceCaption(source));
        updateTvSourceCaption();
        updateTitleAndEpisode();
    }

    private void resolveProviderTorrentSource(PlaybackRequest.Source source,
            long resumePositionMs, boolean playWhenReady) {
        boolean magnetSource = source.uri.regionMatches(true, 0, "magnet:", 0, "magnet:".length());
        boolean remoteMetainfo = isRemoteTorrentMetainfoSource(source);
        if ((!magnetSource || !OrbitTorrentEngine.isValidMagnetSource(source.uri))
                && !remoteMetainfo) {
            currentSource = source;
            attemptedSourceIds.add(source.id);
            failCurrentSource(resumePositionMs,
                    "This provider returned an unsupported torrent source.");
            return;
        }
        if (activeProviderTorrentSession != null
                && source.id.equals(activeProviderTorrentSourceId)
                && source.uri.equals(activeProviderTorrentInput)
                && resolvedProviderTorrentSource != null) {
            loadSource(resolvedProviderTorrentSource, resumePositionMs, playWhenReady);
            return;
        }
        releaseProviderTorrentSession();
        sourceAttemptStartedMs = SystemClock.elapsedRealtime();
        sourceAttemptSequence++;
        sourceAttemptReadyLogged = false;
        sourceAttemptFrameLogged = false;
        logSourceAttempt("torrent-consent", 0);
        attemptedSourceIds.add(source.id);
        currentSource = source;
        dialogSource = source;
        if (activeVerifierHooks != null) activeVerifierHooks.cancelVerifierJob();
        activeVerifierHooks = null;
        activeLinkProvider = null;
        activeLinkPayload = null;
        player.stop();
        player.clearMediaItems();
        showStatus("Waiting for peer-to-peer approval…");
        setControlsVisible(true);
        final PlaybackRequest expectedRequest = request;
        TorrentPlaybackPreferences.requestPermission(this, accepted -> {
            if (isDestroyed() || isFinishing() || request != expectedRequest
                    || currentSource != source) return;
            if (!accepted) {
                failCurrentSource(resumePositionMs,
                        "Torrent playback was not approved. Enable it in Playback settings to continue.");
                return;
            }
            if (remoteMetainfo) {
                showStatus("Loading torrent file…");
                fetchProviderTorrentMetainfo(source, resumePositionMs, playWhenReady,
                        expectedRequest);
            } else {
                startProviderTorrentEngine(source.uri, source, resumePositionMs,
                        playWhenReady, expectedRequest);
            }
        });
    }

    private boolean isRemoteTorrentMetainfoSource(PlaybackRequest.Source source) {
        if (source == null || !"application/x-bittorrent".equalsIgnoreCase(source.mimeType)
                || source.uri.length() > 16_384 || source.uri.indexOf('\\') >= 0) return false;
        try {
            java.net.URI uri = new java.net.URI(source.uri).normalize();
            String scheme = uri.getScheme();
            if (uri.isOpaque() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null || scheme == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getPort() == 0 || uri.getPort() > 65_535) return false;
            return !("http".equalsIgnoreCase(scheme)
                    && (uri.getRawQuery() != null || !source.headers.isEmpty()));
        } catch (java.net.URISyntaxException invalid) {
            return false;
        }
    }

    private void retainTorrentReleaseSource(PlaybackRequest.Source source) {
        if (source == null) return;
        for (PlaybackRequest.Source retained : exactTorrentReleaseSources) {
            if (sameTorrentReleaseSource(retained, source)) return;
        }
        exactTorrentReleaseSources.add(source);
    }

    private void releasePreviousTorrentHandoffs(PlaybackRequest.Source nextSource) {
        for (int index = exactTorrentReleaseSources.size() - 1; index >= 0; index--) {
            PlaybackRequest.Source retained = exactTorrentReleaseSources.get(index);
            if (sameTorrentReleaseSource(retained, nextSource)) continue;
            OrbitTorrentEngine.StreamSessionRelease outcome =
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            this, retained.uri, retained.headers);
            if (outcome != OrbitTorrentEngine.StreamSessionRelease.NOT_ORBIT_STREAM) {
                torrentSessionCleanupAttempted = true;
                if (outcome == OrbitTorrentEngine.StreamSessionRelease.SCHEDULED) {
                    torrentSessionReleased = true;
                }
                exactTorrentReleaseSources.remove(index);
            }
        }
    }

    private static boolean sameTorrentReleaseSource(PlaybackRequest.Source first,
            PlaybackRequest.Source second) {
        return first != null && second != null && first.uri.equals(second.uri)
                && first.headers.equals(second.headers);
    }

    private void fetchProviderTorrentMetainfo(PlaybackRequest.Source source,
            long resumePositionMs, boolean playWhenReady, PlaybackRequest expectedRequest) {
        TorrentMetainfoFetcher.Cancellation cancellation =
                new TorrentMetainfoFetcher.Cancellation();
        activeProviderTorrentFetch = cancellation;
        activeProviderTorrentSourceId = source.id;
        activeProviderTorrentInput = source.uri;
        try {
            TORRENT_FETCH_EXECUTOR.execute(() -> {
                java.io.File staged = null;
                boolean failed = false;
                try {
                    staged = TorrentMetainfoFetcher.fetchAndStage(
                            getApplicationContext(), source.uri, source.headers, cancellation);
                } catch (Exception | LinkageError unavailable) {
                    failed = true;
                }
                final java.io.File result = staged;
                final boolean fetchFailed = failed;
                if (cancellation.isCancelled()) {
                    TorrentLibraryStore.removeStagedFileIfUnreferenced(
                            getApplicationContext(), result);
                    return;
                }
                if (!main.post(() -> {
                    if (activeProviderTorrentFetch == cancellation) activeProviderTorrentFetch = null;
                    boolean current = !isDestroyed() && !isFinishing()
                            && request == expectedRequest && currentSource == source;
                    if (!current || cancellation.isCancelled()) {
                        TorrentLibraryStore.removeStagedFileIfUnreferenced(
                                getApplicationContext(), result);
                        return;
                    }
                    if (fetchFailed || result == null) {
                        failCurrentSource(resumePositionMs,
                                "Orbit could not retrieve a valid torrent file from this provider.");
                        return;
                    }
                    startProviderTorrentEngine(result.toURI().toString(), source,
                            resumePositionMs, playWhenReady, expectedRequest);
                })) {
                    TorrentLibraryStore.removeStagedFileIfUnreferenced(
                            getApplicationContext(), result);
                }
            });
        } catch (RuntimeException rejected) {
            if (activeProviderTorrentFetch == cancellation) activeProviderTorrentFetch = null;
            cancellation.cancel();
            failCurrentSource(resumePositionMs,
                    "Orbit could not start the torrent file request.");
        }
    }

    private void startProviderTorrentEngine(String engineSource, PlaybackRequest.Source source,
            long resumePositionMs, boolean playWhenReady, PlaybackRequest expectedRequest) {
        OrbitTorrentEngine.playSourceAfterConsent(this, engineSource,
                callback -> callback.onDecision(TorrentPlaybackPreferences.isEnabled(this)),
                new OrbitTorrentEngine.PlaybackCallback() {
                    @Override public void onReady(OrbitTorrentEngine.Session session) {
                        if (session == null || isDestroyed() || isFinishing()
                                || request != expectedRequest || currentSource != source) {
                            if (session != null) OrbitTorrentEngine.release(
                                    OrbitPlayerActivity.this, session);
                            return;
                        }
                        activeProviderTorrentSession = session;
                        torrentSessionReleased = false;
                        torrentSessionCleanupAttempted = false;
                        activeProviderTorrentSourceId = source.id;
                        activeProviderTorrentInput = source.uri;
                        String resolvedMimeType =
                                "application/x-bittorrent".equalsIgnoreCase(source.mimeType)
                                        ? "" : source.mimeType;
                        PlaybackRequest.Source resolved = new PlaybackRequest.Source(
                                source.id, source.label, session.getStreamUri(), resolvedMimeType,
                                session.getRequestHeaders(), source.subtitles, source.audioTracks,
                                source.cs3PlaybackHooks);
                        if (source.providerLinkMetadataAvailable) {
                            resolved.setProviderLinkMetadata(source.providerLinkName,
                                    source.providerLinkSource, source.providerLinkQuality,
                                    source.providerLinkFormat, source.providerAttribution);
                        }
                        resolved.unsupportedSubtitleCount = source.unsupportedSubtitleCount;
                        resolvedProviderTorrentSource = resolved;
                        loadSource(resolved, resumePositionMs, playWhenReady);
                    }

                    @Override public void onDenied() {
                        if (!isDestroyed() && !isFinishing() && request == expectedRequest
                                && currentSource == source) {
                            failCurrentSource(resumePositionMs,
                                    "Torrent playback was not approved.");
                        }
                    }

                    @Override public void onError(String safeMessage) {
                        if (!isDestroyed() && !isFinishing() && request == expectedRequest
                                && currentSource == source) {
                            failCurrentSource(resumePositionMs,
                                    TextUtils.isEmpty(safeMessage)
                                            ? "Torrent playback could not be prepared."
                                            : safeMessage);
                        }
                    }
                });
    }

    private boolean releaseProviderTorrentSession() {
        TorrentMetainfoFetcher.Cancellation fetch = activeProviderTorrentFetch;
        activeProviderTorrentFetch = null;
        if (fetch != null) fetch.cancel();
        OrbitTorrentEngine.Session session = activeProviderTorrentSession;
        activeProviderTorrentSession = null;
        resolvedProviderTorrentSource = null;
        activeProviderTorrentSourceId = "";
        activeProviderTorrentInput = "";
        if (session != null) {
            torrentSessionCleanupAttempted = true;
            try {
                if (OrbitTorrentEngine.release(this, session)) torrentSessionReleased = true;
            }
            catch (RuntimeException ignored) { /* Best-effort torrent cleanup. */ }
        }
        return session != null;
    }

    private long safeCurrentPositionForSourceChange() {
        if (player == null) return 0L;
        long positionMs = Math.max(0L, player.getCurrentPosition());
        long durationMs = player.getDuration();
        if (durationMs > 0L) positionMs = Math.min(positionMs, durationMs);
        return positionMs;
    }

    private boolean isPlayerErrorForCurrentSource() {
        if (player == null || currentSource == null) return false;
        MediaItem mediaItem = player.getCurrentMediaItem();
        return mediaItem != null && currentSource.id.equals(mediaItem.mediaId);
    }

    private void prepareManualSourceSelection(PlaybackRequest.Source source) {
        if (source == null) return;
        cancelRecoveryLinks();
        cancelLiveNetworkRetry();
        liveNetworkRetryAttempts = 0;
        liveWindowRecoveryAttempts = 0;
        attemptedSourceIds.remove(source.id);
        failedSourceIds.remove(source.id);
        sourceFailoverPending = false;
        pendingSourceFailoverPositionMs = 0L;
        pendingSourceFailureMessage = null;
        retryingSourceFailureMessage = null;
    }

    private void failCurrentSource(long resumePositionMs) {
        failCurrentSource(resumePositionMs, PlaybackStatusMessages.sourceFailureMessage());
    }

    private void failCurrentSource(long resumePositionMs, String failureMessage) {
        lastSourceFailed = true;
        sourceFailoverPending = true;
        pendingSourceFailoverPositionMs = Math.max(0L, resumePositionMs);
        pendingSourceFailureMessage = failureMessage;
        logSourceAttempt("failover_pending", 0);
        if (currentSource != null) failedSourceIds.add(currentSource.id);
        final PlaybackRequest expectedRequest = request;
        final PlaybackRequest.Source expectedSource = currentSource;
        // Each failure advances on a fresh main-loop turn, including synchronous source rejection.
        main.post(() -> {
            if (!isFinishing() && !isDestroyed() && request == expectedRequest
                    && currentSource == expectedSource && sourceFailoverPending) {
                continueSourceFailover();
            }
        });
    }

    private PlaybackRequest.Source nextUnattemptedSourceAfterCurrent() {
        if (request == null || currentSource == null) return null;
        List<PlaybackRequest.Source> sources = request.sources;
        ArrayList<String> sourceIds = new ArrayList<>(sources.size());
        for (PlaybackRequest.Source source : sources) {
            if (resumeSourceBindingActive && !ContinueResumeTarget.isUniquePinnedSource(
                    sources, source, resumePinnedProviderId, resumePinnedSourceFingerprint)) continue;
            sourceIds.add(source.id);
        }
        int nextIndex = SourceFailoverPolicy.nextUnattemptedIndexAfterCurrent(sourceIds,
                currentSource.id, attemptedSourceIds, failedSourceIds);
        if (nextIndex < 0) return null;
        String selectedId = sourceIds.get(nextIndex);
        for (PlaybackRequest.Source source : sources) if (selectedId.equals(source.id)) return source;
        return null;
    }

    /** Advances once per failed source, preserving the current in-episode position when possible. */
    private void continueSourceFailover() {
        if (!sourceFailoverPending) return;
        PlaybackRequest.Source next = nextUnattemptedSourceAfterCurrent();
        if (next != null) {
            logSourceAttempt("switch", 0);
            long resumePositionMs = pendingSourceFailoverPositionMs;
            sourceFailoverPending = false;
            pendingSourceFailoverPositionMs = 0L;
            retryingSourceFailureMessage = pendingSourceFailureMessage;
            pendingSourceFailureMessage = null;
            showStatus(PlaybackStatusMessages.sourceLoadingMessage(retryingSourceFailureMessage));
            setControlsVisible(true);
            loadSource(next, resumePositionMs, true);
            return;
        }
        if (!providerResolutionTerminal) {
            showStatus(PlaybackStatusMessages.waitingForNextSource(pendingSourceFailureMessage));
            setControlsVisible(true);
            return;
        }
        if (tryRefreshExhaustedCachedLinks()) return;
        if (providerOperationCoordinator != null && request != null && activeLinkProvider != null) {
            providerOperationCoordinator.playbackLinkCache().invalidate(activeLinkProvider,
                    request.profileId, activeLinkPayload);
        }
        sourceFailoverPending = false;
        pendingSourceFailoverPositionMs = 0L;
        pendingSourceFailureMessage = null;
        retryingSourceFailureMessage = null;
        lastSourceFailed = true;
        showStatus("No playable links available. Choose another source or press Back to exit.");
        setControlsVisible(true);
        notifyObserverError();
    }

    private boolean tryRefreshExhaustedCachedLinks() {
        // Refresh only the actual cached owner; keep other provider sources.
        if (request != null && currentSource != null && currentSource.playbackOwner != null)
            return tryRefreshUnifiedOwner();
        if (request == null || !activeLinksFromCache || refreshedExhaustedLinks
                || refreshingExhaustedLinks || providerOperationCoordinator == null
                || activeLinkProvider == null || TextUtils.isEmpty(activeLinkPayload)
                || !isCurrentProviderRegistration(activeLinkProvider, request.profileId)) return false;
        refreshedExhaustedLinks = true;
        refreshingExhaustedLinks = true;
        cancelNextLinkPreload();
        providerOperationCoordinator.playbackLinkCache().invalidate(activeLinkProvider,
                request.profileId, activeLinkPayload);
        freshExtractionPosition = pendingSourceFailoverPositionMs;
        final PlaybackRequest expected = request;
        final int generation = ++recoveryGeneration;
        showStatus("Refreshing expired sources…");
        try {
            recoveryLinksBatch = providerOperationCoordinator.loadLinksProgressively(
                    activeLinkProvider, activeLinkPayload, false,
                    ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(activeLinkProvider),
                    outcomes -> main.post(() -> finishRecoveryLinks(expected, generation, outcomes)));
            return true;
        } catch (RuntimeException unavailable) {
            refreshingExhaustedLinks = false;
            return false;
        }
    }

    private boolean tryRefreshUnifiedOwner() {
        if (request == null || refreshingExhaustedLinks || providerOperationCoordinator == null) return false;
        ResolvedProviderTarget owner = null;
        // Prefer the owner with a diagnosed expiry over unrelated cached owners.
        for (int pass = 0; pass < 2 && owner == null; pass++) {
            for (PlaybackRequest.Source source : request.sources) {
                ResolvedProviderTarget target = source.playbackOwner;
                if (target == null) continue;
                boolean expired = expiredUnifiedOwners.contains(target.provider);
                if ((pass == 0) != expired) continue;
                if (UnifiedOwnerRecoveryPolicy.mayRefresh(source.fromPlaybackCache, expired, target.isCurrent(),
                        request.profileId.equals(target.profileId), refreshedUnifiedOwners.contains(target.provider))) {
                    refreshedUnifiedOwners.add(target.provider);
                    owner = target;
                    break;
                }
            }
        }
        if (owner == null) return false;
        final ResolvedProviderTarget selected = owner;
        final PlaybackRequest expected = request;
        final int generation = ++recoveryGeneration;
        final long position = pendingSourceFailoverPositionMs;
        try {
            cancelNextLinkPreload();
            String payload = selected.payloadFor(selected.provider);
            refreshingExhaustedLinks = true;
            providerOperationCoordinator.playbackLinkCache().invalidate(selected.provider, selected.profileId, payload);
            showStatus("Refreshing expired sources…");
            recoveryLinksBatch = providerOperationCoordinator.loadLinksProgressively(selected.provider,
                    payload, false, ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(selected.provider),
                    outcomes -> main.post(() -> finishUnifiedRecovery(expected, generation, selected, position, outcomes)));
            return true;
        } catch (RuntimeException stale) {
            refreshingExhaustedLinks = false;
            return tryRefreshUnifiedOwner();
        }
    }

    private static boolean isExpiredProviderResponse(Throwable error) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof InvalidResponseCodeException
                    && UnifiedOwnerRecoveryPolicy.mayBeExpired(((InvalidResponseCodeException) cause).responseCode))
                return true;
        }
        return false;
    }

    private void finishUnifiedRecovery(PlaybackRequest expected, int generation,
            ResolvedProviderTarget owner, long position, List<ProviderOutcome<ProviderLinkResult>> outcomes) {
        if (request != expected || generation != recoveryGeneration || isFinishing() || isDestroyed()) return;
        ProviderOutcome<ProviderLinkResult> outcome = outcomes == null || outcomes.isEmpty() ? null : outcomes.get(0);
        if (outcome != null && !outcome.isTerminal()) return;
        if (recoveryLinksBatch != null) recoveryLinksBatch.close();
        recoveryLinksBatch = null;
        refreshingExhaustedLinks = false;
        PlaybackRequest fresh = null;
        if (owner.isCurrent() && outcome != null && outcome.status != ProviderOutcome.Status.CANCELLED && outcome.value != null) {
            try {
                fresh = expected.refreshOwnedSources(owner, outcome.value, position);
                fresh.activateProviderHooks(providerOperationCoordinator);
                if (owner.permitsCacheReuse())
                    rememberPlaybackLinks(owner.provider, owner.profileId, owner.payloadFor(owner.provider), outcome);
            } catch (RuntimeException invalid) {
                if (fresh != null) fresh.closeProviderHooks();
                fresh = null;
            }
        }
        if (fresh == null) {
            continueSourceFailover();
            return;
        }
        for (PlaybackRequest.Source source : fresh.sources) {
            if (source.playbackOwner != null && source.playbackOwner.provider == owner.provider) {
                attemptedSourceIds.remove(source.id);
                failedSourceIds.remove(source.id);
            }
        }
        expected.closeProviderHooks();
        request = fresh;
        PlaybackRequest.Source retrySource = automaticResumeSource(fresh);
        currentSource = retrySource == null ? fresh.getDefaultSource() : retrySource;
        if (retrySource != null) loadSource(retrySource, position, true);
        else if (resumeSourceBindingActive) showResumeSourceSelectionRequired();
        refreshProviderSourceLabels();
    }

    private void finishRecoveryLinks(PlaybackRequest expected, int generation,
            List<ProviderOutcome<ProviderLinkResult>> outcomes) {
        if (generation != recoveryGeneration || request != expected || isFinishing() || isDestroyed()) return;
        ProviderOutcome<ProviderLinkResult> outcome = outcomes == null || outcomes.isEmpty()
                ? null : outcomes.get(0);
        if (outcome != null && outcome.status == ProviderOutcome.Status.LOADING) return;
        if (recoveryLinksBatch != null) recoveryLinksBatch.close();
        recoveryLinksBatch = null;
        refreshingExhaustedLinks = false;
        activeLinksFromCache = false;
        if (outcome != null && outcome.status != ProviderOutcome.Status.CANCELLED
                && outcome.value != null && isCurrentProviderRegistration(activeLinkProvider, expected.profileId)) {
            PlaybackRequest fresh;
            try {
                fresh = PlaybackRequest.fromProviderLinkResult(expected.profileId, expected.observerKey,
                        expected.media, expected.episode, outcome.value, activeLinkProvider.descriptor().name,
                        freshExtractionPosition, expected.queue).withEpisodeCatalogue(expected.episodeCatalogue);
                SourcePreferences.apply(this, fresh);
                fresh.activateProviderHooks(providerOperationCoordinator);
            } catch (RuntimeException invalid) { fresh = null; }
            if (fresh != null) {
                rememberPlaybackLinks(activeLinkProvider, expected.profileId, activeLinkPayload, outcome);
                expected.closeProviderHooks();
                request = fresh;
                attemptedSourceIds.clear();
                failedSourceIds.clear();
                sourceFailoverPending = false;
                pendingSourceFailoverPositionMs = 0L;
                pendingSourceFailureMessage = null;
                PlaybackRequest.Source retrySource = automaticResumeSource(fresh);
                currentSource = retrySource == null ? fresh.getDefaultSource() : retrySource;
                if (retrySource != null) loadSource(retrySource, freshExtractionPosition, true);
                else if (resumeSourceBindingActive) showResumeSourceSelectionRequired();
                refreshProviderSourceLabels();
                return;
            }
        }
        continueSourceFailover();
    }

    private void cancelRecoveryLinks() {
        recoveryGeneration++;
        if (recoveryLinksBatch != null) recoveryLinksBatch.close();
        recoveryLinksBatch = null;
        refreshingExhaustedLinks = false;
    }

    private void maybePreloadNextLinks() {
        if (request == null || player == null || !activityResumed || !player.isPlaying()
                || player.getPlaybackState() != Player.STATE_READY || queuedEpisodeResolution != null
                || sourceFailoverPending || refreshingExhaustedLinks || nextLinkPreload != null
                || request.ephemeral || request.queue.isEmpty() || providerOperationCoordinator == null) return;
        long duration = player.getDuration();
        if (duration < 30_000L || player.getCurrentPosition() < duration - duration / 5L) return;
        PlaybackRequest.QueueItem next = request.queue.get(0);
        if (!next.isLazy() || request.episode.id.equals(preloadAttemptedEpisode)) return;
        MediaProvider provider = currentProviderForQueuedEpisode(next, request.profileId);
        if (next.alternativeOnly || !isCurrentProviderRegistration(provider, request.profileId)) return;
        preloadAttemptedEpisode = request.episode.id;
        if (providerOperationCoordinator.cachedPlaybackOutcome(provider, request.profileId,
                next.providerData, true) != null) return;
        NextLinkPreload preload = new NextLinkPreload(provider, request.profileId, next);
        nextLinkPreload = preload;
        try {
            preload.batch = providerOperationCoordinator.loadLinksProgressively(provider,
                    next.providerData, false, ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(provider),
                    outcomes -> main.post(() -> onPreloadedLinks(preload, outcomes)));
        } catch (RuntimeException unavailable) {
            nextLinkPreload = null;
        }
    }

    private void onPreloadedLinks(NextLinkPreload preload, List<ProviderOutcome<ProviderLinkResult>> outcomes) {
        if (preload.joinedGeneration != 0) {
            if (joinedUnifiedPreload != null && unifiedQueuedBatch != null) {
                onUnifiedQueuedLinks(preload.joinedGeneration, unifiedQueuedBatch.snapshot());
                return;
            }
            onQueuedEpisodeLinksChanged(preload.joinedGeneration, outcomes);
            return;
        }
        if (nextLinkPreload != preload || isFinishing() || isDestroyed()) return;
        ProviderOutcome<ProviderLinkResult> outcome = outcomes == null || outcomes.isEmpty()
                ? null : outcomes.get(0);
        if (outcome != null && outcome.status == ProviderOutcome.Status.LOADING) return;
        if (request != null && !request.queue.isEmpty()
                && preload.matches(currentProviderForQueuedEpisode(request.queue.get(0), request.profileId),
                        request.profileId, request.queue.get(0))
                && isCurrentProviderRegistration(preload.provider, preload.profile)) {
            rememberPlaybackLinks(preload.provider, preload.profile, preload.payload, outcome);
            // Hook-bearing results cannot enter the ordinary playback cache. Keep a short,
            // exact-owner handoff window instead of discarding the completed extraction.
            if (outcome != null && outcome.status == ProviderOutcome.Status.SUCCESS
                    && outcome.value != null && !outcome.value.links.isEmpty()
                    && providerOperationCoordinator != null
                    && providerOperationCoordinator.cachedPlaybackOutcome(preload.provider, preload.profile,
                            preload.payload, true) == null) {
                if (preload.expiryTask == null) {
                    preload.completedAt = SystemClock.elapsedRealtime();
                    preload.expiryTask = () -> { if (nextLinkPreload == preload) cancelNextLinkPreload(); };
                    main.postDelayed(preload.expiryTask, NextEpisodePreloadIdentity.COMPLETED_TTL_MS);
                }
                return;
            }
        }
        cancelNextLinkPreload();
    }

    private void cancelNextLinkPreload() {
        NextLinkPreload preload = nextLinkPreload;
        nextLinkPreload = null;
        if (preload != null) {
            if (preload.expiryTask != null) main.removeCallbacks(preload.expiryTask);
            if (preload.batch != null) preload.batch.close();
        }
    }

    private void onCurrentItemEnded() {
        onCurrentItemEnded(false);
    }

    /** Ignore a delayed end notification if the player has already moved to another item. */
    private void handlePlayerEndedStateChanged() {
        if (player == null || player.getPlaybackState() != Player.STATE_ENDED) return;
        onCurrentItemEnded();
    }

    private void onCurrentItemEnded(boolean selectedNextPrompt) {
        if (itemEndHandled) return;
        // The player can deliver a delayed STATE_ENDED event from the previous
        // media item while the next queued episode is being prepared. Do not let
        // that stale event consume another queue entry before playback starts.
        // An explicit Next prompt remains valid even before the new item starts.
        if (!selectedNextPrompt && !startedForCurrentItem) return;
        if (queuedEpisodeResolution != null) {
            if (!selectedNextPrompt) {
                if (queuedEpisodeResolution.playbackStarted) {
                    queuedEpisodeNaturalEndPending = true;
                }
                recordCurrentEpisodeCompletion();
            }
            return;
        }
        if (request == null || request.queue.isEmpty()) {
            finishPlayback(StopReason.COMPLETED);
            return;
        }
        if (!selectedNextPrompt) recordCurrentEpisodeCompletion();
        else persistContinuationCompletion();
        beginQueuedEpisodeAdvance(selectedNextPrompt, selectedNextPrompt);
    }

    private void advanceToNextEpisodeFromControl() {
        beginQueuedEpisodeAdvance(currentEpisodeCompletionRecorded, false);
    }

    /** Resolves only the next queued descriptor, leaving the current item untouched on failure. */
    private void beginQueuedEpisodeAdvance(boolean completeCurrentOnSuccess, boolean saveAtDuration) {
        if (request == null || request.queue.isEmpty()) return;
        beginEpisodeAdvance(request.queue.get(0), completeCurrentOnSuccess, saveAtDuration,
                false, activityResumed);
    }

    private void beginEpisodeAdvance(PlaybackRequest.QueueItem next,
            boolean completeCurrentOnSuccess, boolean saveAtDuration,
            boolean fromEpisodeCatalogue, boolean playWhenReadyOnSuccess) {
        if (itemEndHandled || queuedEpisodeResolution != null || request == null || next == null) return;
        if (fromEpisodeCatalogue) {
            if (!request.containsEpisodeCatalogueItem(next)) return;
        } else if (request.queue.isEmpty()
                || !request.queue.get(0).id.equals(next.id)) return;
        if (!next.isLazy()) {
            if (fromEpisodeCatalogue) {
                restorePlayerAfterEpisodeSelectionFailure(playWhenReadyOnSuccess);
                showNextEpisodeUnavailable(next);
                return;
            }
            PlaybackRequest nextRequest;
            try {
                nextRequest = request.startNext(next);
                cancelNextLinkPreload();
                cancelRecoveryLinks();
                activeLinkProvider = null;
                activeLinkPayload = null;
                activeLinksFromCache = false;
                preloadAttemptedEpisode = "";
            } catch (RuntimeException invalidQueueItem) {
                showNextEpisodeUnavailable(next);
                return;
            }
            commitQueuedEpisodeAdvance(next, nextRequest, completeCurrentOnSuccess,
                    saveAtDuration, fromEpisodeCatalogue ? playWhenReadyOnSuccess : activityResumed);
            return;
        }

        MediaProvider provider = currentProviderForQueuedEpisode(next, request.profileId);
        OrbitApplication application = getApplication() instanceof OrbitApplication
                ? (OrbitApplication) getApplication() : null;
        providerOperationCoordinator = application == null
                ? null : application.getProviderOperationCoordinator();
        if (provider == null || providerOperationCoordinator == null) {
            restorePlayerAfterEpisodeSelectionFailure(fromEpisodeCatalogue
                    && playWhenReadyOnSuccess);
            showNextEpisodeUnavailable(next);
            return;
        }
        cancelInitialProviderLinkResolutionForEpisodeTransition();
        cancelRecoveryLinks();
        final int generation = ++queuedEpisodeResolutionGeneration;
        queuedEpisodeNaturalEndPending = false;
        QueuedEpisodeResolution resolution = new QueuedEpisodeResolution(generation, next,
                request.profileId, provider, fromEpisodeCatalogue,
                completeCurrentOnSuccess, saveAtDuration, playWhenReadyOnSuccess);
        queuedEpisodeResolution = resolution;
        updateNextEpisodeButton();
        if (promptButton != null) promptButton.setEnabled(false);
        showStatus("Finding links for " + safeLabel(next.episode.title.isEmpty()
                ? next.media.title : next.episode.title) + "…");
        showQueuedSkipLinkButton();
        try {
            if (unifiedDetails != null) {
                PlaybackTargetIdentity identity = unifiedIdentity(next.episode);
                if (identity == null) throw new IllegalArgumentException("Exact episode not found");
                NextLinkPreload preload = nextLinkPreload;
                if (preload != null && preload.batch != null
                        && preload.matches(provider, request.profileId, next)
                        && isCurrentProviderRegistration(provider, request.profileId)) {
                    joinedUnifiedPreload = new ResolvedProviderTarget(provider, request.profileId, next.providerData);
                    nextLinkPreload = null;
                    if (preload.expiryTask != null) main.removeCallbacks(preload.expiryTask);
                    preload.joinedGeneration = generation;
                    queuedEpisodeLinksBatch = preload.batch;
                } else {
                    cancelNextLinkPreload();
                }
                unifiedQueuedBatch = beginUnifiedDiscovery(provider, request.profileId,
                        joinedUnifiedPreload == null ? next.providerData : "",
                        identity, coalescedDiscoveryListener(outcomes -> onUnifiedQueuedLinks(generation, outcomes)));
                onUnifiedQueuedLinks(generation, unifiedQueuedBatch.snapshot());
                return;
            }
            ProviderOutcome<ProviderLinkResult> cached = providerOperationCoordinator.cachedPlaybackOutcome(
                    provider, request.profileId, next.providerData, true);
            if (cached != null && queuedPlayableSourceCount(resolution, cached.value) > 0) {
                cancelNextLinkPreload();
                resolution.fromCache = true;
                completeQueuedLinkDiscovery(resolution, cached);
                return;
            }
            NextLinkPreload preload = nextLinkPreload;
            if (preload != null && preload.batch != null
                    && preload.matches(provider, request.profileId, next)) {
                nextLinkPreload = null;
                if (preload.expiryTask != null) main.removeCallbacks(preload.expiryTask);
                preload.joinedGeneration = generation;
                queuedEpisodeLinksBatch = preload.batch;
                onQueuedEpisodeLinksChanged(generation, preload.batch.snapshot());
                return;
            }
            cancelNextLinkPreload();
            long timeoutMs = ProviderOperationCoordinator.boundedLinkResolutionTimeoutMs(provider);
            queuedEpisodeLinksBatch = providerOperationCoordinator.loadLinksProgressively(provider,
                    next.providerData, false, timeoutMs, outcomes -> main.post(() ->
                            onQueuedEpisodeLinksChanged(generation, outcomes)));
        } catch (RuntimeException unavailable) {
            if (unifiedQueuedBatch != null) unifiedQueuedBatch.close();
            unifiedQueuedBatch = null;
            if (queuedEpisodeLinksBatch != null) queuedEpisodeLinksBatch.close();
            queuedEpisodeLinksBatch = null;
            joinedUnifiedPreload = null;
            queuedEpisodeResolution = null;
            removeQueuedSkipLinkButton();
            updateNextEpisodeButton();
            if (promptButton != null) promptButton.setEnabled(true);
            restorePlayerAfterEpisodeSelectionFailure(fromEpisodeCatalogue
                    && playWhenReadyOnSuccess);
            showNextEpisodeUnavailable(next);
        }
    }

    private void cancelInitialProviderLinkResolutionForEpisodeTransition() {
        cancelContinueResumeWork();
        discoveryProjection.clear();
        if (deferredProviderPlayback == null && providerLinksBatch == null && unifiedInitialBatch == null) return;
        if (unifiedInitialBatch != null) unifiedInitialBatch.close();
        unifiedInitialBatch = null;
        cancelDeferredProviderResolutionTrace();
        providerResolutionGeneration++;
        providerResolutionTerminal = true;
        deferredProviderPlayback = null;
        if (providerLinksBatch != null) providerLinksBatch.close();
        providerLinksBatch = null;
    }

    private MediaProvider currentProviderForQueuedEpisode(PlaybackRequest.QueueItem item,
            String profileId) {
        try {
            if (item == null || request == null || TextUtils.isEmpty(profileId)
                    || !TextUtils.equals(item.providerId, request.media.providerId)
                    || !TextUtils.equals(item.media.stableId, request.media.stableId)
                    || !TextUtils.equals(item.media.providerId, item.providerId)
                    || TextUtils.isEmpty(item.episode.id)) return null;
            MediaProvider original = playbackProviderRegistration;
            if (original == null || original.descriptor() == null
                    || !TextUtils.equals(item.providerId, original.descriptor().id)
                    || !(unifiedDetails != null ? isCurrentOriginRegistration(original, profileId)
                            : isCurrentProviderRegistration(original, profileId))) return null;
            if (!(getApplication() instanceof OrbitApplication)) return null;
            OrbitApplication application = (OrbitApplication) getApplication();
            com.auras.orbit.profile.LocalProfileStore.Profile active =
                    application.getLocalProfileStore().getActiveProfile();
            if (active == null || !TextUtils.equals(profileId, active.id)) return null;
            if (unifiedDetails != null) return original;
            if (item.alternativeOnly) return null;
            for (MediaProvider candidate : application.getMediaProvidersForProfile(profileId)) {
                if (candidate == null || candidate.descriptor() == null
                        || !TextUtils.equals(item.providerId, candidate.descriptor().id)
                        || !TextUtils.equals(original.owningPluginId(), candidate.owningPluginId())
                        || !isCurrentProviderRegistration(candidate, profileId)) continue;
                return candidate;
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        return null;
    }

    private boolean isCurrentOriginRegistration(MediaProvider provider, String profileId) {
        try {
            return provider != null && TextUtils.equals(profileId, provider.profileScopeId())
                    && provider.isRegistrationCurrent() && getApplication() instanceof OrbitApplication
                    && profileId.equals(((OrbitApplication) getApplication()).getLocalProfileStore().getActiveProfileId());
        } catch (RuntimeException stale) { return false; }
    }

    private boolean isCurrentProviderRegistration(MediaProvider provider, String profileId) {
        try {
            return provider != null && provider.descriptor() != null
                    && provider.descriptor().playback && provider.descriptor().links
                    && TextUtils.equals(profileId, provider.profileScopeId())
                    && provider.isRegistrationCurrent();
        } catch (RuntimeException stale) {
            return false;
        }
    }

    private boolean isQueuedEpisodeResolutionCurrent(QueuedEpisodeResolution resolution) {
        if (resolution == null || queuedEpisodeResolution != resolution
                || resolution.generation != queuedEpisodeResolutionGeneration
                || request == null || isFinishing() || isDestroyed()
                || !TextUtils.equals(request.profileId, resolution.profileId)) return false;
        if (unifiedDetails != null) {
            if (!isCurrentOriginRegistration(resolution.provider, resolution.profileId)
                    || !isCurrentOriginRegistration(playbackProviderRegistration, resolution.profileId)) return false;
        } else if (!isCurrentProviderRegistration(resolution.provider, resolution.profileId)
                || !isCurrentProviderRegistration(playbackProviderRegistration,
                        resolution.profileId)) return false;
        if (resolution.playbackStarted) {
            if (!TextUtils.equals(request.media.stableId, resolution.item.media.stableId)
                    || !TextUtils.equals(request.episode.id, resolution.item.episode.id)) return false;
        } else if (resolution.fromEpisodeCatalogue) {
            if (!request.containsEpisodeCatalogueItem(resolution.item)) return false;
        } else if (request.queue.isEmpty()
                || !TextUtils.equals(request.queue.get(0).id, resolution.item.id)) return false;
        return currentProviderForQueuedEpisode(resolution.item, resolution.profileId) != null;
    }

    private PlaybackRequest createQueuedEpisodeRequest(
            QueuedEpisodeResolution resolution, ProviderLinkResult result) {
        if (resolution == null || request == null || result == null) {
            throw new IllegalArgumentException("Queued provider links are required.");
        }
        String providerName = resolution.provider.descriptor().name;
        PlaybackRequest next = resolution.fromEpisodeCatalogue
                ? request.startCatalogueEpisode(resolution.item, result, providerName, null)
                : request.startNext(resolution.item, result, providerName, null);
        return next;
    }

    private void showQueuedSkipLinkButton() {
        removeQueuedSkipLinkButton();
        if (root == null) return;
        queuedSkipLinkLoadingButton = button("Skip Loading (0)", v -> skipQueuedLinkDiscovery());
        queuedSkipLinkLoadingButton.setTag("player_skip_queued_link_loading");
        queuedSkipLinkLoadingButton.setEnabled(false);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(230), dp(52),
                unifiedDetails!=null?Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL:Gravity.CENTER);
        if(unifiedDetails!=null)params.bottomMargin=dp(64);
        root.addView(queuedSkipLinkLoadingButton, params);
    }

    private void removeQueuedSkipLinkButton() {
        if (queuedSkipLinkLoadingButton != null && queuedSkipLinkLoadingButton.getParent()
                instanceof ViewGroup) {
            ((ViewGroup) queuedSkipLinkLoadingButton.getParent()).removeView(queuedSkipLinkLoadingButton);
        }
        queuedSkipLinkLoadingButton = null;
    }

    private int queuedPlayableSourceCount(QueuedEpisodeResolution resolution, ProviderLinkResult result) {
        if (result == null) return 0;
        try { return createQueuedEpisodeRequest(resolution, result).sources.size(); }
        catch (RuntimeException invalid) { return 0; }
    }

    private void skipQueuedLinkDiscovery() {
        if (unifiedQueuedBatch != null) {
            if (isQueuedEpisodeResolutionCurrent(queuedEpisodeResolution)
                    && !PlaybackRequest.ownedSources(mergeJoinedPreload(
                            unifiedQueuedBatch.snapshot(), false)).isEmpty())
                finishUnifiedQueued(queuedEpisodeResolution);
            return;
        }
        QueuedEpisodeResolution resolution = queuedEpisodeResolution;
        if (!isQueuedEpisodeResolutionCurrent(resolution) || queuedEpisodeLinksBatch == null) return;
        List<ProviderOutcome<ProviderLinkResult>> snapshot = queuedEpisodeLinksBatch.snapshot();
        ProviderOutcome<ProviderLinkResult> latest = snapshot.isEmpty() ? null : snapshot.get(0);
        if (latest == null || queuedPlayableSourceCount(resolution, latest.value) == 0) return;
        completeQueuedLinkDiscovery(resolution, latest);
    }

    private void onUnifiedQueuedLinks(int generation,
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes) {
        QueuedEpisodeResolution resolution = queuedEpisodeResolution;
        if (resolution == null || generation != resolution.generation || unifiedQueuedBatch == null) return;
        if (!isQueuedEpisodeResolutionCurrent(resolution)) {
            finishQueuedEpisodeResolution(resolution);
            restorePlayerAfterEpisodeSelectionFailure(resolution.fromEpisodeCatalogue && resolution.playWhenReadyOnSuccess);
            showStatus("The active profile or provider changed.");
            return;
        }
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> combined =
                mergeJoinedPreload(unifiedQueuedBatch.snapshot(), false);
        if (allUnifiedTerminal(combined)) finishUnifiedQueued(resolution);
        else {
            long projectionStarted=System.nanoTime();
            List<PlaybackRequest.Source> sources=discoveryProjection.project(combined);
            com.auras.orbit.providers.DiscoveryTiming.record(-1,0,"episode-ui-projection",System.nanoTime()-projectionStarted);
            PlaybackDiscoveryPresentation presentation=PlaybackDiscoveryPresentation.from(combined,sources,false);
            showStatus(presentation.compact(6));
            updateSkipLinkButton(queuedSkipLinkLoadingButton,sources.size());
        }
    }

    private List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> mergeJoinedPreload(
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> alternatives, boolean freeze) {
        if (joinedUnifiedPreload == null || queuedEpisodeLinksBatch == null) return alternatives;
        List<ProviderOutcome<ProviderLinkResult>> preload = freeze
                ? queuedEpisodeLinksBatch.closeAndSnapshot() : queuedEpisodeLinksBatch.snapshot();
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> combined = new ArrayList<>();
        if (!preload.isEmpty()) {
            ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> owned =
                    UnifiedPlaybackDiscovery.ownPreloadedOutcome(joinedUnifiedPreload, preload.get(0));
            if (owned != null) combined.add(owned);
        }
        combined.addAll(alternatives);
        return combined;
    }

    private void finishUnifiedQueued(QueuedEpisodeResolution resolution) {
        if (unifiedQueuedBatch == null || !isQueuedEpisodeResolutionCurrent(resolution)) return;
        discoveryProjection.clear();
        queuedEpisodeResolutionGeneration++;
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> frozen =
                mergeJoinedPreload(unifiedQueuedBatch.closeAndSnapshot(), true);
        unifiedQueuedBatch = null;
        PlaybackRequest next = null;
        try {
            List<PlaybackRequest.Source> sources=PlaybackRequest.ownedSources(frozen);
            reportDiscovery(PlaybackDiscoveryPresentation.from(frozen,sources,true),"episode");
            next = request.startOwnedEpisode(resolution.item, sources,
                    resolution.fromEpisodeCatalogue);
            SourcePreferences.apply(this, next);
            next.activateProviderHooks(providerOperationCoordinator);
            cacheOwnedResults(frozen);
        } catch (RuntimeException invalid) {
            if (next != null) next.closeProviderHooks();
            next = null;
        }
        finishQueuedEpisodeResolution(resolution);
        if (next == null) {
            if (player != null && player.getPlaybackState() == Player.STATE_ENDED) recordCurrentEpisodeCompletion();
            restorePlayerAfterEpisodeSelectionFailure(resolution.fromEpisodeCatalogue && resolution.playWhenReadyOnSuccess);
            showNextEpisodeUnavailable(resolution.item);
            return;
        }
        hideStatus();
        refreshedExhaustedLinks = false;
        preloadAttemptedEpisode = "";
        commitQueuedEpisodeAdvance(resolution.item, next, resolution.completeCurrentOnSuccess,
                resolution.saveAtDuration, resolution.fromEpisodeCatalogue
                        ? resolution.playWhenReadyOnSuccess : activityResumed);
    }

    private void onQueuedEpisodeLinksChanged(int generation,
            List<ProviderOutcome<ProviderLinkResult>> outcomes) {
        QueuedEpisodeResolution resolution = queuedEpisodeResolution;
        if (resolution == null || generation != resolution.generation) return;
        ProviderOutcome<ProviderLinkResult> outcome = outcomes == null || outcomes.isEmpty()
                ? null : outcomes.get(0);
        if (!isQueuedEpisodeResolutionCurrent(resolution)) {
            finishQueuedEpisodeResolution(resolution);
            queuedEpisodeNaturalEndPending = false;
            restorePlayerAfterEpisodeSelectionFailure(
                    resolution.fromEpisodeCatalogue && resolution.playWhenReadyOnSuccess);
            showStatus("The active profile or provider changed. Choose another title to continue.");
            return;
        }
        if (outcome != null && outcome.status == ProviderOutcome.Status.LOADING) {
            updateSkipLinkButton(queuedSkipLinkLoadingButton,
                    queuedPlayableSourceCount(resolution, outcome.value));
            return;
        }
        completeQueuedLinkDiscovery(resolution, outcome);
    }

    private void completeQueuedLinkDiscovery(QueuedEpisodeResolution resolution,
            ProviderOutcome<ProviderLinkResult> outcome) {
        if (!isQueuedEpisodeResolutionCurrent(resolution)) return;
        queuedEpisodeResolutionGeneration++;
        ProviderBatch<ProviderLinkResult> batch = queuedEpisodeLinksBatch;
        queuedEpisodeLinksBatch = null;
        if (batch != null) {
            List<ProviderOutcome<ProviderLinkResult>> frozen = batch.closeAndSnapshot();
            if (!frozen.isEmpty()) outcome = frozen.get(0);
        }
        PlaybackRequest nextRequest = null;
        if (outcome != null && outcome.status != ProviderOutcome.Status.CANCELLED
                && outcome.value != null) {
            try {
                nextRequest = createQueuedEpisodeRequest(resolution, outcome.value);
                SourcePreferences.apply(this, nextRequest);
                nextRequest.activateProviderHooks(providerOperationCoordinator);
            } catch (RuntimeException invalid) { nextRequest = null; }
        }
        finishQueuedEpisodeResolution(resolution);
        if (nextRequest == null) {
            if (player != null && player.getPlaybackState() == Player.STATE_ENDED) {
                recordCurrentEpisodeCompletion();
            }
            restorePlayerAfterEpisodeSelectionFailure(
                    resolution.fromEpisodeCatalogue && resolution.playWhenReadyOnSuccess);
            showNextEpisodeUnavailable(resolution.item);
            return;
        }
        hideStatus();
        if (!resolution.fromCache) rememberPlaybackLinks(resolution.provider, resolution.profileId,
                resolution.item.providerData, outcome);
        activeLinkProvider = resolution.provider;
        activeLinkPayload = resolution.item.providerData;
        activeLinksFromCache = resolution.fromCache;
        refreshedExhaustedLinks = false;
        preloadAttemptedEpisode = "";
        commitQueuedEpisodeAdvance(resolution.item, nextRequest,
                resolution.completeCurrentOnSuccess, resolution.saveAtDuration,
                resolution.fromEpisodeCatalogue ? resolution.playWhenReadyOnSuccess : activityResumed);
    }

    private void mergeQueuedEpisodeLinkSnapshot(QueuedEpisodeResolution resolution,
            ProviderLinkResult result) {
        PlaybackRequest.Source activeSource = currentSource;
        List<PlaybackRequest.Subtitle> previousSubtitles = activeSource == null
                ? Collections.emptyList() : new ArrayList<>(activeSource.subtitles);
        request.mergeProviderLinkResult(result, resolution.provider.descriptor().name,
                providerOperationCoordinator);
        refreshProviderSourceLabels();
        if (activeSource != null && activeSource == currentSource
                && !sameProviderSubtitles(previousSubtitles, activeSource.subtitles)
                && player != null && !sourceFailoverPending) {
            long resumePositionMs = safeCurrentPositionForSourceChange();
            boolean playWhenReady = player.getPlayWhenReady();
            loadSource(activeSource, resumePositionMs, playWhenReady);
        }
        if (sourceFailoverPending) continueSourceFailover();
    }

    private void finishQueuedEpisodeResolution(QueuedEpisodeResolution resolution) {
        discoveryProjection.clear();
        if (queuedEpisodeResolution != resolution) return;
        if (unifiedQueuedBatch != null) unifiedQueuedBatch.close();
        unifiedQueuedBatch = null;
        joinedUnifiedPreload = null;
        if (queuedEpisodeLinksBatch != null) queuedEpisodeLinksBatch.close();
        queuedEpisodeLinksBatch = null;
        queuedEpisodeResolution = null;
        removeQueuedSkipLinkButton();
        updateNextEpisodeButton();
        if (promptButton != null) promptButton.setEnabled(true);
    }

    private void recordCurrentEpisodeCompletion() {
        if (currentEpisodeCompletionRecorded) return;
        persistContinuationCompletion();
        sendObserverProgress();
        notifyObserverStopped(StopReason.COMPLETED);
        currentEpisodeCompletionRecorded = true;
    }

    private boolean persistContinuationCompletion() {
        if (continuationCompletionPersisted) return true;
        if (request == null || request.ephemeral || request.media == null
                || request.episode == null || libraryStore == null
                || TextUtils.isEmpty(request.profileId) || TextUtils.isEmpty(request.media.stableId)
                || "LIVE".equalsIgnoreCase(request.media.mediaType)) return false;
        boolean series = "SERIES".equalsIgnoreCase(request.media.mediaType);
        if (series && TextUtils.isEmpty(request.episode.id)) return false;
        if (!series && !"MOVIE".equalsIgnoreCase(request.media.mediaType)) return false;
        PlaybackRequest.QueueItem next = series && !request.queue.isEmpty()
                ? request.queue.get(0) : null;
        if (next != null && (!TextUtils.equals(next.media.stableId, request.media.stableId)
                || !TextUtils.equals(next.media.providerId, request.media.providerId)
                || TextUtils.isEmpty(next.episode.id)
                || TextUtils.equals(next.episode.id, request.episode.id))) next = null;
        String artwork = next == null ? "" : next.episode.artworkRef;
        if (!ArtworkRepository.isLibraryReferenceForProfile(request.profileId, artwork)
                || !ArtworkRepository.isRetainedFileAvailable(getApplicationContext(), artwork)) {
            artwork = "";
        }
        try {
            SavedTitle title = new SavedTitle(request.media.stableId, request.media.providerId,
                    request.media.title, request.media.mediaType, request.media.detailUrl,
                    request.media.posterUri, request.media.year, request.media.summary,
                    request.media.creator);
            long duration = player == null ? 0L : Math.max(0L, player.getDuration());
            long position = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
            continuationCompletionPersisted = libraryStore.recordPlaybackCompletion(
                    request.profileId, title, position, duration, request.episode.id,
                    request.episode.title, request.episode.season, request.episode.number,
                    next == null ? "" : next.episode.id, next == null ? "" : next.episode.title,
                    next == null ? -1 : next.episode.season, next == null ? -1 : next.episode.number,
                    artwork);
            if (continuationCompletionPersisted) com.auras.orbit.tvhome.TvHomeIntegration.schedule(this);
            if (continuationCompletionPersisted && next != null) {
                queueMissingContinuationArtwork(request, next.episode);
            }
            return continuationCompletionPersisted;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void commitQueuedEpisodeAdvance(PlaybackRequest.QueueItem item,
            PlaybackRequest nextRequest, boolean completeCurrentOnSuccess, boolean saveAtDuration,
            boolean playWhenReady) {
        if (itemEndHandled || request == null || item == null || nextRequest == null) return;
        if (!currentEpisodeCompletionRecorded) {
            boolean complete = completeCurrentOnSuccess;
            if (complete) persistContinuationCompletion();
            else saveProgress();
            sendObserverProgress();
            notifyObserverStopped(complete ? StopReason.COMPLETED : StopReason.USER_EXIT);
            currentEpisodeCompletionRecorded = complete;
        }
        itemEndHandled = true;
        releaseTorrentPlaybackSession();
        dismissSourcesDialog();
        PlaybackRequest previousRequest = request;
        refreshedUnifiedOwners.clear();
        expiredUnifiedOwners.clear();
        clearResumeSourceBinding();
        request = nextRequest;
        previousRequest.closeProviderHooks();
        releaseUnreferencedSubtitleDocumentGrants();
        attemptedSourceIds.clear();
        failedSourceIds.clear();
        sourceFailoverPending = false;
        playerErrorHandledForCurrentLoad = false;
        pendingSourceFailoverPositionMs = 0L;
        // Track IDs can be provider-local positions (for example, audio-track-0),
        // so selection must not follow a queue transition even when the next item
        // happens to expose the same ID.
        selectedExternalAudioTrackId = "";
        externalAudioTrackGroup = null;
        pendingExternalAudioTrackSelection = false;
        pendingNativeAudioTrackSelection = false;
        pendingNativeAudioGroupId = "";
        pendingNativeAudioTrackIndex = -1;
        nativeAudioTrackSelected = false;
        resetAudioSelectionOverrides();
        resetVideoSelectionOverrides();
        torrentSessionReleased = false;
        torrentSessionCleanupAttempted = false;
        currentSource = request.getDefaultSource();
        updateTitleAndEpisode();
        activePromptId = "";
        currentEpisodeCompletionRecorded = false;
        continuationCompletionPersisted = false;
        queuedEpisodeNaturalEndPending = false;
        selectedSubtitleId = "";
        pendingSubtitleId = "";
        dialogSubtitleId = "";
        subtitlesEnabled = false;
        if (player != null) {
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
        }
        updateCaptionsButton();
        observerReadyForCurrentItem = false;
        startedForCurrentItem = false;
        setControlsVisible(true);
        long episodeResume = libraryStore == null ? 0L : libraryStore.getEpisodeResumePosition(
                request.profileId,request.media.stableId,request.media.providerId,request.episode.id);
        loadSource(currentSource, episodeResume, playWhenReady && activityResumed);
        requestDiscoveredSkipSegments();
    }

    private void showNextEpisodeUnavailable(PlaybackRequest.QueueItem item) {
        String title = item == null || item.episode.title.isEmpty()
                ? item == null ? "the next episode" : item.media.title : item.episode.title;
        showStatus("No playable links were found for " + safeLabel(title) + ". Choose another source or return to Details.");
        setControlsVisible(true);
        main.postDelayed(this::hideStatus, 5_000L);
    }

    private void openSourcesDialog() {
        openSourcesDialog(false);
    }

    private void openSourcesDialog(boolean focusSubtitles) {
        if (request == null) return;
        dismissSourcesDialog();
        final Dialog dialog = new Dialog(this);
        sourcesDialog = dialog;
        dialogSource = currentSource;
        dialogSubtitleId = subtitlesEnabled ? selectedSubtitleId : "";
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, 0, 0, 0);
        panel.setBackgroundColor(0xFF111518);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout headingBlock = new LinearLayout(this);
        headingBlock.setOrientation(LinearLayout.VERTICAL);
        headingBlock.setGravity(Gravity.CENTER_VERTICAL);
        if (television) {
            headingBlock.addView(text("Sources", 20, TEXT, true));
        } else {
            headingBlock.addView(text("PLAYBACK OPTIONS", 10, TEAL, true));
            headingBlock.addView(text("Sources & subtitles", 17, TEXT, true));
            headingBlock.addView(text("Subtitle availability can vary by selected link.",
                    11, MUTED, false));
        }
        header.addView(headingBlock, new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(button("×", v -> dialog.dismiss()), new LinearLayout.LayoutParams(dp(44), dp(44)));
        panel.addView(header);
        View headerDivider = new View(this);
        headerDivider.setBackgroundColor(0x44293037);
        panel.addView(headerDivider, new LinearLayout.LayoutParams(-1, dp(1)));

        LinearLayout panes = new LinearLayout(this);
        panes.setOrientation(LinearLayout.HORIZONTAL);
        panes.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout sourcePane = new LinearLayout(this);
        sourcePane.setOrientation(LinearLayout.VERTICAL);
        LinearLayout subtitlePane = new LinearLayout(this);
        subtitlePane.setOrientation(LinearLayout.VERTICAL);
        sourcePane.setPadding(dp(8), dp(4), dp(10), dp(4));
        subtitlePane.setPadding(dp(10), dp(4), dp(8), dp(4));
        providerSourceHeading = text(television
                        ? "LINKS · " + request.sources.size()
                        : "VIDEO LINKS · " + request.sources.size() + " AVAILABLE",
                13, TEAL, true);
        sourcePane.addView(providerSourceHeading);
        subtitlePane.addView(text(television ? "SUBTITLES" : "SUBTITLES · THIS LINK",
                13, TEAL, true));
        RecyclerView sourceRows = new RecyclerView(this);
        sourceRows.setLayoutManager(new LinearLayoutManager(this, RecyclerView.VERTICAL, false));
        sourceRows.setItemAnimator(null);
        providerSourceRows = sourceRows;
        providerSourceLayoutManager = (LinearLayoutManager) sourceRows.getLayoutManager();
        providerSourceAdapter = new ProviderSourceAdapter();
        sourceRows.setAdapter(providerSourceAdapter);
        ScrollView subtitleScroll = new ScrollView(this);
        LinearLayout subtitleRows = new LinearLayout(this);
        subtitleRows.setOrientation(LinearLayout.VERTICAL);
        providerSubtitleRows = subtitleRows;
        subtitleScroll.addView(subtitleRows);
        sourcePane.addView(sourceRows, new LinearLayout.LayoutParams(-1, 0, 1f));
        subtitlePane.addView(subtitleScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams paneParams = new LinearLayout.LayoutParams(0, -1, 1f);
        panes.addView(sourcePane, paneParams);
        View divider = new View(this);
        divider.setBackgroundColor(0x443B8D80);
        panes.addView(divider, new LinearLayout.LayoutParams(dp(1), -1));
        panes.addView(subtitlePane, new LinearLayout.LayoutParams(0, -1, 1f));
        panel.addView(panes, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView selectionCaption = text(providerDialogSelectionCaption(currentSource,
                        dialogSubtitleId),
                12, MUTED, false);
        if (television) {
            selectionCaption.setSingleLine(true);
            selectionCaption.setEllipsize(TextUtils.TruncateAt.END);
        }
        providerSelectionCaption = selectionCaption;
        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(14), dp(7), dp(14), dp(7));
        View footerDivider = new View(this);
        footerDivider.setBackgroundColor(0x44293037);
        panel.addView(footerDivider, new LinearLayout.LayoutParams(-1, dp(1)));
        footer.addView(selectionCaption, new LinearLayout.LayoutParams(0, -2, 1f));
        Button apply = button("Apply & play", v -> {
            PlaybackRequest.Source chosenSource = dialogSource;
            String chosenSubtitle = dialogSubtitleId;
            dialog.dismiss();
            boolean subtitleNeedsSourceReload = chosenSource == currentSource
                    && chosenSubtitle.startsWith("external:")
                    && !hasLoadedSubtitleTrack(chosenSubtitle);
            if (chosenSource != currentSource || player.getPlayerError() != null
                    || player.getCurrentMediaItem() == null || lastSourceFailed
                    || subtitleNeedsSourceReload) {
                pendingSubtitleId = chosenSubtitle;
                long resumePositionMs = sourceFailoverPending
                        ? pendingSourceFailoverPositionMs : safeCurrentPositionForSourceChange();
                prepareManualSourceSelection(chosenSource);
                loadSource(chosenSource, resumePositionMs, true);
            } else {
                cancelRecoveryLinks();
                applySubtitleChoice(chosenSubtitle);
                player.play();
                setControlsVisible(false);
            }
            infoView.setText(getString(R.string.player_source_and_subtitle_caption,
                    sourceCaption(chosenSource),
                    subtitleCaption(subtitlesEnabled ? selectedSubtitleId : "")));
            updateTvSourceCaption();
        });
        if (television) {
            providerDialogApplyButtonId = View.generateViewId();
            apply.setId(providerDialogApplyButtonId);
        }
        footer.addView(apply, marginLayout(6, 0));
        panel.addView(footer);

        fillSubtitleRows(subtitleRows, dialogSource, selectionCaption);
        dialog.setContentView(panel);
        dialog.setCancelable(true);
        dialog.setOnDismissListener(d -> {
            if (sourcesDialog == dialog) {
                providerSourceRefreshGeneration++;
                sourcesDialog = null;
                providerSourceRows = null;
                providerSourceAdapter = null;
                providerSourceLayoutManager = null;
                providerSubtitleRows = null;
                providerSelectionCaption = null;
                providerSourceHeading = null;
                providerDialogApplyButtonId = View.NO_ID;
                rememberProviderSubtitleRows(null);
            }
            scheduleControlsHide();
        });
        dialog.show();
        updateProviderDialogRows();
        if (focusSubtitles) focusSubtitleChoices(subtitleRows);
        else sourceRows.post(() -> {
            View firstRow = sourceRows.getLayoutManager() == null ? null
                    : sourceRows.getLayoutManager().findViewByPosition(0);
            if (firstRow != null) firstRow.requestFocus();
        });
        Window window = dialog.getWindow();
        if (window != null) {
            applyImmersiveSystemBars(window);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.72f;
            window.setAttributes(lp);
            window.setLayout(-1, -1);
        }
        setControlsVisible(true);
    }

    static String providerSourceRowFocusTag(String sourceId) {
        return PROVIDER_SOURCE_ROW_FOCUS_PREFIX + (sourceId == null ? "" : sourceId);
    }

    private static String sourceIdFromProviderSourceRowFocusTag(String tag) {
        return tag != null && tag.startsWith(PROVIDER_SOURCE_ROW_FOCUS_PREFIX)
                ? tag.substring(PROVIDER_SOURCE_ROW_FOCUS_PREFIX.length()) : null;
    }

    private static int sourceIndexForId(List<PlaybackRequest.Source> sources, String sourceId) {
        if (sources == null || TextUtils.isEmpty(sourceId)) return -1;
        for (int index = 0; index < sources.size(); index++) {
            PlaybackRequest.Source source = sources.get(index);
            if (source != null && sourceId.equals(source.id)) return index;
        }
        return -1;
    }

    private final class ProviderSourceAdapter extends RecyclerView.Adapter<ProviderSourceViewHolder> {
        private List<PlaybackRequest.Source> items = Collections.emptyList();

        ProviderSourceAdapter() {
            if (request != null) items = new ArrayList<>(request.sources);
        }

        void refresh() {
            int previousCount = items.size();
            items = request == null ? Collections.emptyList() : new ArrayList<>(request.sources);
            int updatedCount = items.size();
            int sharedCount = Math.min(previousCount, updatedCount);
            if (sharedCount > 0) notifyItemRangeChanged(0, sharedCount);
            if (updatedCount > previousCount) {
                notifyItemRangeInserted(previousCount, updatedCount - previousCount);
            } else if (updatedCount < previousCount) {
                notifyItemRangeRemoved(updatedCount, previousCount - updatedCount);
            }
        }

        @Override public ProviderSourceViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            Button row = button("", null);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(66)));
            row.setSingleLine(true);
            row.setMaxLines(1);
            row.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.setAllCaps(false);
            return new ProviderSourceViewHolder(row);
        }

        @Override public void onBindViewHolder(ProviderSourceViewHolder holder, int position) {
            if (position < 0 || position >= items.size()) return;
            PlaybackRequest.Source source = items.get(position);
            Button row = holder.row;
            row.setText(providerSourceRowText(source));
            row.setContentDescription(providerSourceRowAccessibilityLabel(source));
            row.setTag(providerSourceRowFocusTag(source.id));
            row.setBackground(roundRect(source == dialogSource ? 0x55242E33 : SURFACE, dp(5)));
            row.setOnClickListener(view -> {
                String sourceId = sourceIdFromProviderSourceRowFocusTag(
                        view.getTag() instanceof String ? (String) view.getTag() : null);
                selectProviderSource(sourceId);
            });
        }

        @Override public int getItemCount() {
            return items.size();
        }
    }

    private static final class ProviderSourceViewHolder extends RecyclerView.ViewHolder {
        final Button row;

        ProviderSourceViewHolder(Button row) {
            super(row);
            this.row = row;
        }
    }

    private String providerOwnedLabel(PlaybackRequest.Source source,ProviderLinkLabelFormatter.DisplayParts metadata) {
        String label=metadata==null?safeLabel(source.label):metadata.mainLabel;
        String owner=PlaybackDiscoveryPresentation.ownerName(source);
        if(owner.isEmpty()&&metadata!=null)owner=metadata.providerAttribution;
        return owner.isEmpty()?label:owner+" · "+label;
    }

    private CharSequence providerSourceRowText(PlaybackRequest.Source source) {
        ProviderLinkLabelFormatter.DisplayParts metadata = source.providerLinkDisplayParts();
        return (source == dialogSource ? "●  " : "○  ")
                + providerOwnedLabel(source,metadata)
                + (source == currentSource ? "   · Playing" : "   · Ready");
    }

    private String providerSourceRowAccessibilityLabel(PlaybackRequest.Source source) {
        ProviderLinkLabelFormatter.DisplayParts metadata = source.providerLinkDisplayParts();
        String label = providerOwnedLabel(source,metadata);
        String selection = source == dialogSource ? "Selected source: " : "Source: ";
        String state = source == currentSource ? "Currently playing." : "Ready to play.";
        return selection + label + ". " + state;
    }

    private void selectProviderSource(String sourceId) {
        if (request == null || providerSourceAdapter == null) return;
        int sourceIndex = sourceIndexForId(request.sources, sourceId);
        if (sourceIndex < 0) return;
        int previousSelection = sourceIndexForId(request.sources,
                dialogSource == null ? null : dialogSource.id);
        PlaybackRequest.Source source = request.sources.get(sourceIndex);
        dialogSource = source;
        dialogSubtitleId = source == currentSource && subtitlesEnabled ? selectedSubtitleId : "";
        if (previousSelection >= 0) providerSourceAdapter.notifyItemChanged(previousSelection);
        if (sourceIndex != previousSelection) providerSourceAdapter.notifyItemChanged(sourceIndex);
        refillSubtitleRowsPreservingFocus(providerSubtitleRows, dialogSource,
                providerSelectionCaption);
        providerSelectionCaption.setText(providerDialogSelectionCaption(dialogSource,
                dialogSubtitleId));
    }

    private void fillSubtitleRows(LinearLayout rows, PlaybackRequest.Source source, TextView caption) {
        rows.removeAllViews();
        Button searchOnline = button("⌕  Search online", v -> openOnlineSubtitleSearch(source));
        linkSubtitleRowToApply(searchOnline);
        searchOnline.setTag("subtitle-action:search");
        searchOnline.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        rows.addView(searchOnline, new LinearLayout.LayoutParams(-1, dp(48)));
        Button loadLocal = button(television ? "▣  Load file" : "▣  Load subtitle file",
                v -> openSubtitleDocumentPicker());
        linkSubtitleRowToApply(loadLocal);
        loadLocal.setTag("subtitle-action:file");
        loadLocal.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        rows.addView(loadLocal, new LinearLayout.LayoutParams(-1, dp(48)));
        Button off = button((dialogSubtitleId.isEmpty() ? "●  " : "○  ") + "Off", v -> {
            dialogSubtitleId = "";
            refillSubtitleRowsPreservingFocus(rows, source, caption, "subtitle-off");
            caption.setText(providerDialogSelectionCaption(dialogSource, dialogSubtitleId));
        });
        linkSubtitleRowToApply(off);
        off.setTag("subtitle-off");
        off.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        rows.addView(off, new LinearLayout.LayoutParams(-1, dp(48)));

        boolean hasOptions = false;
        List<TrackChoice> visibleEmbedded = visibleEmbeddedSubtitleChoices(source);
        List<String> distinctSubtitleNames = subtitleDisplayNames(source, visibleEmbedded);

        if (!television && !source.subtitles.isEmpty()) {
            rows.addView(text("REPORTED DURING LINK LOADING", 10, TEAL, true),
                    marginParams(-1, -2, 2, dp(8), 0, dp(2)));
        }
        for (int i = 0; i < source.subtitles.size(); i++) {
            PlaybackRequest.Subtitle subtitle = source.subtitles.get(i);
            hasOptions = true;
            String id = "external:" + subtitle.id;
            String choiceTag = "subtitle-choice:" + id;
            String displayName = distinctSubtitleNames.get(i);
            Button option = button((id.equals(dialogSubtitleId) ? "●  " : "○  ") + displayName, v -> {
                dialogSubtitleId = id;
                refillSubtitleRowsPreservingFocus(rows, source, caption, choiceTag);
                caption.setText(providerDialogSelectionCaption(dialogSource, dialogSubtitleId));
            });
            linkSubtitleRowToApply(option);
            option.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            option.setTag(choiceTag);
            rows.addView(option, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        if (!visibleEmbedded.isEmpty()) {
            if (!television) rows.addView(text("EMBEDDED IN SELECTED VIDEO", 10, TEAL, true),
                    marginParams(-1, -2, 2, dp(8), 0, dp(2)));
            for (int i = 0; i < visibleEmbedded.size(); i++) {
                TrackChoice track = visibleEmbedded.get(i);
                String id = track.choiceId;
                String choiceTag = "subtitle-choice:" + id;
                hasOptions = true;
                String displayName = distinctSubtitleNames.get(source.subtitles.size() + i);
                Button option = button((id.equals(dialogSubtitleId) ? "●  " : "○  ") + displayName, v -> {
                    dialogSubtitleId = id;
                    refillSubtitleRowsPreservingFocus(rows, source, caption, choiceTag);
                    caption.setText(providerDialogSelectionCaption(dialogSource, dialogSubtitleId));
                });
                linkSubtitleRowToApply(option);
                option.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                option.setTag(choiceTag);
                rows.addView(option, new LinearLayout.LayoutParams(-1, dp(48)));
            }
        }
        if (source.unsupportedSubtitleCount > 0) {
            String skippedSubtitleText = television
                    ? source.unsupportedSubtitleCount + " unsupported subtitle(s) skipped."
                    : "Skipped " + source.unsupportedSubtitleCount
                            + " provider subtitle candidate(s): invalid or unsafe URL/headers, "
                            + "or beyond the 30-track limit.";
            rows.addView(text(skippedSubtitleText, 11, MUTED, false),
                    marginParams(-1, -2, 2, dp(8), 0, dp(4)));
        }
        if (!hasOptions) {
            rows.addView(text(television ? "No other subtitles for this link."
                    : "No other subtitles are available for this link.", 12, MUTED, false),
                    marginParams(-1, -2, 0, dp(8), 0, 0));
        }
        if (rows == providerSubtitleRows) rememberProviderSubtitleRows(source);
    }

    private String providerDialogSelectionCaption(PlaybackRequest.Source source, String subtitleId) {
        String sourceLabel = television ? safeLabel(source.label) : sourceCaption(source);
        return sourceLabel + subtitleCaption(subtitleId);
    }

    private List<TrackChoice> visibleEmbeddedSubtitleChoices(PlaybackRequest.Source source) {
        if (source != currentSource || player == null) return Collections.emptyList();
        ArrayList<TrackChoice> visible = new ArrayList<>();
        for (TrackChoice track : getTrackChoices(C.TRACK_TYPE_TEXT)) {
            if (track.choiceId.startsWith("external:")
                    && hasSubtitleId(source, track.choiceId.substring("external:".length()))) continue;
            visible.add(track);
        }
        return visible;
    }

    private List<String> subtitleDisplayNames(PlaybackRequest.Source source,
            List<TrackChoice> embedded) {
        ArrayList<String> names = new ArrayList<>();
        for (int i = 0; i < source.subtitles.size(); i++) {
            PlaybackRequest.Subtitle subtitle = source.subtitles.get(i);
            names.add(SubtitleDisplayNameFormatter.format(subtitle.language, subtitle.label,
                    (subtitle.selectionFlags & C.SELECTION_FLAG_FORCED) != 0, false, i + 1));
        }
        for (TrackChoice track : embedded) names.add(track.name);
        return SubtitleDisplayNameFormatter.disambiguate(names);
    }

    private void linkSubtitleRowToApply(Button row) {
        if (television && providerDialogApplyButtonId != View.NO_ID) {
            row.setNextFocusRightId(providerDialogApplyButtonId);
        }
    }

    private void refillSubtitleRowsPreservingFocus(LinearLayout rows,
            PlaybackRequest.Source source, TextView caption) {
        View focused = getCurrentFocus();
        Object tag = focused != null && focused.getParent() == rows ? focused.getTag() : null;
        refillSubtitleRowsPreservingFocus(rows, source, caption,
                tag instanceof String ? (String) tag : null);
    }

    private void refillSubtitleRowsPreservingFocus(LinearLayout rows,
            PlaybackRequest.Source source, TextView caption, String focusTag) {
        ScrollView scrollView = rows.getParent() instanceof ScrollView
                ? (ScrollView) rows.getParent() : null;
        int scrollY = scrollView == null ? 0 : scrollView.getScrollY();
        int focusChoiceIndex = subtitleChoiceIndexForTag(rows, focusTag);
        fillSubtitleRows(rows, source, caption);
        View restored = focusTag == null ? null : rows.findViewWithTag(focusTag);
        if (restored == null && focusChoiceIndex >= 0) {
            restored = subtitleChoiceAtOrNearest(rows, focusChoiceIndex);
        }
        if (restored != null) {
            restored.requestFocus();
        } else if (scrollView != null && scrollY > 0) {
            scrollView.post(() -> {
                if (rows.getParent() == scrollView) scrollView.scrollTo(0, scrollY);
            });
        }
    }

    private static int subtitleChoiceIndexForTag(LinearLayout rows, String focusTag) {
        if (rows == null || TextUtils.isEmpty(focusTag)) return -1;
        int choiceIndex = 0;
        for (int index = 0; index < rows.getChildCount(); index++) {
            View child = rows.getChildAt(index);
            if (!isSubtitleChoiceRow(child)) continue;
            if (focusTag.equals(child.getTag())) return choiceIndex;
            choiceIndex++;
        }
        return -1;
    }

    private static View subtitleChoiceAtOrNearest(LinearLayout rows, int requestedIndex) {
        View nearest = null;
        int choiceIndex = 0;
        for (int index = 0; index < rows.getChildCount(); index++) {
            View child = rows.getChildAt(index);
            if (!isSubtitleChoiceRow(child)) continue;
            if (choiceIndex >= requestedIndex) return child;
            nearest = child;
            choiceIndex++;
        }
        return nearest;
    }

    private static boolean isSubtitleChoiceRow(View view) {
        if (!(view instanceof Button)) return false;
        Object tag = view.getTag();
        return "subtitle-off".equals(tag)
                || (tag instanceof String && ((String) tag).startsWith("subtitle-choice:"));
    }

    private void openSubtitleDocumentPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_OPEN_SUBTITLE_DOCUMENT);
        } catch (RuntimeException unavailablePicker) {
            showStatus("No document picker is available.");
            main.postDelayed(this::hideStatus, 2200L);
        }
    }

    @Override @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_OPEN_SUBTITLE_DOCUMENT || resultCode != RESULT_OK
                || data == null || data.getData() == null) return;
        Uri document = data.getData();
        PlaybackRequest.Source source = dialogSource == null ? currentSource : dialogSource;
        if (source == null || request == null || !request.sources.contains(source)) {
            showStatus("Choose a subtitle for an active playback source.");
            main.postDelayed(this::hideStatus, 2200L);
            return;
        }
        String name = documentDisplayName(document);
        String mimeType = subtitleMimeType(document.toString(), name,
                getContentResolver().getType(document));
        if (!SubtitleDocumentGrantPolicy.isAcceptedDocument(true,
                document.toString(), mimeType)) {
            showStatus("Subtitle format unavailable. Choose VTT, SRT, TTML/XML, SSA, or ASS.");
            main.postDelayed(this::hideStatus, 2600L);
            return;
        }
        if (source.subtitles.size() >= 30) {
            showStatus("This link already has the maximum number of subtitles.");
            main.postDelayed(this::hideStatus, 2200L);
            return;
        }
        boolean readGrantPersisted = SubtitleDocumentGrantManager.persistAcceptedReadGrant(
                this, document, data.getFlags());
        if (!SubtitleDocumentGrantPolicy.canAddToPlayback(true, document.toString(), mimeType,
                readGrantPersisted)) {
            showStatus("File access could not be saved. Choose a document that allows ongoing read access.");
            main.postDelayed(this::hideStatus, 3000L);
            return;
        }
        String id = "local-subtitle-" + UUID.randomUUID();
        try {
            int previousCount = source.subtitles.size();
            source.addSubtitles(Collections.singletonList(new PlaybackRequest.Subtitle(
                    id, safeLabel(name), "", document.toString(), mimeType, 0)));
            if (source.subtitles.size() == previousCount) {
                releaseUnreferencedSubtitleDocumentGrants();
                showStatus("This link already has the maximum number of subtitles.");
                main.postDelayed(this::hideStatus, 2200L);
                return;
            }
            dialogSubtitleId = "external:" + id;
            refreshSubtitleRows(source);
            showStatus("Subtitle added. Select Apply & play to use it.");
            main.postDelayed(this::hideStatus, 2200L);
        } catch (RuntimeException invalidDocument) {
            releaseUnreferencedSubtitleDocumentGrants();
            showStatus("This subtitle file could not be added.");
            main.postDelayed(this::hideStatus, 2200L);
        }
    }

    private String documentDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameColumn >= 0) {
                    String name = cursor.getString(nameColumn);
                    if (!TextUtils.isEmpty(name)) return name;
                }
            }
        } catch (RuntimeException ignored) { }
        String fallback = uri.getLastPathSegment();
        return TextUtils.isEmpty(fallback) ? "Subtitle file" : fallback;
    }

    private String subtitleMimeType(String uriValue, String displayName, String contentType) {
        return SubtitleFormat.mimeType(uriValue, contentType, displayName);
    }

    private static String supportedSubtitleContentType(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return null;
        String supported = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry == null || entry.getKey() == null
                    || !"Content-Type".equalsIgnoreCase(entry.getKey())) continue;
            String candidate = SubtitleFormat.allowedMime(entry.getValue());
            if (candidate == null || supported != null && !supported.equals(candidate)) return null;
            supported = candidate;
        }
        return supported;
    }

    private void openOnlineSubtitleSearch(PlaybackRequest.Source source) {
        if (request == null || source == null
                || !AccountManager.Companion.isActiveProfile(request.profileId)) {
            showStatus("Subtitle search requires the active Orbit profile.");
            main.postDelayed(this::hideStatus, 2200L);
            return;
        }
        EditText queryInput = new EditText(this);
        queryInput.setSingleLine(true);
        queryInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        queryInput.setHint("Movie or series title");
        queryInput.setText(request.media.title);
        queryInput.setSelection(queryInput.length());
        new android.app.AlertDialog.Builder(this)
                .setTitle("Search online subtitles")
                .setView(queryInput)
                .setPositiveButton("Search", (dialog, which) -> runSubtitleSearch(
                        source, queryInput.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void runSubtitleSearch(PlaybackRequest.Source source, String queryText) {
        if (request == null || source == null || !request.sources.contains(source)
                || !AccountManager.Companion.isActiveProfile(request.profileId)) return;
        String query = TextUtils.isEmpty(queryText) ? request.media.title : queryText;
        String preferredLanguage = SubtitlePreferences.languageChoice(this, request.profileId);
        if (SubtitleDefaults.AUTO.equals(preferredLanguage) || SubtitleDefaults.NONE.equals(preferredLanguage)) {
            preferredLanguage = Locale.getDefault().toLanguageTag();
        }
        Integer season = request.episode.season > 0 ? request.episode.season : null;
        Integer episode = request.episode.number > 0 ? request.episode.number : null;
        Integer year = null;
        try { year = Integer.valueOf(request.media.year); } catch (RuntimeException ignored) { }
        AbstractSubtitleEntities.SubtitleSearch search = new AbstractSubtitleEntities.SubtitleSearch(
                query, preferredLanguage, null, null, null, null, episode, season, year);
        showStatus("Searching connected subtitle providers…");
        com.auras.orbit.player.SubtitleSearchGateway.search(request.profileId, search,
                new SubtitleSearchGateway.Callback() {
                    @Override public void onSearchComplete(
                            List<SubtitleSearchGateway.SearchResult> results, int failedProviders,
                            int authenticationRequiredProviders,
                            int authenticationFailedProviders) {
                        main.post(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                showOnlineSubtitleResults(source, results, failedProviders,
                                        authenticationRequiredProviders, authenticationFailedProviders);
                            }
                        });
                    }
                    @Override public void onSubtitleLoaded(String providerId,
                            AbstractSubtitleEntities.SubtitleEntity entity,
                            List<SubtitleResource.SingleSubtitleResource> resources, boolean failed,
                            boolean authenticationFailed) {
                        // Search results are loaded only after the user selects one; this callback
                        // is intentionally handled by loadOnlineSubtitleResult below.
                    }
                });
    }

    private void showOnlineSubtitleResults(PlaybackRequest.Source source,
            List<SubtitleSearchGateway.SearchResult> results, int failedProviders,
            int authenticationRequiredProviders, int authenticationFailedProviders) {
        hideStatus();
        if (request == null || source == null || !request.sources.contains(source)
                || !AccountManager.Companion.isActiveProfile(request.profileId)) return;
        if (results == null || results.isEmpty()) {
            String message = authenticationRequiredProviders > 0
                    ? "Sign in to the subtitle provider(s) in Settings → Connections, then search again."
                    : authenticationFailedProviders > 0
                    ? "Saved subtitle credentials were rejected. Sign in again in Settings → Connections."
                    : failedProviders > 0
                    ? "Subtitle providers could not complete the search. Check Connections and try again."
                    : "No online subtitle matches were found.";
            showStatus(message);
            main.postDelayed(this::hideStatus, 3000L);
            return;
        }
        String[] labels = new String[results.size()];
        for (int index = 0; index < results.size(); index++) {
            SubtitleSearchGateway.SearchResult result = results.get(index);
            String language = safeSubtitleLanguage(result.getEntity().getLang());
            labels[index] = safeResultLabel(result.getEntity().getName()) + "  ·  "
                    + (language.isEmpty() ? "Language not specified" : language) + "  ·  "
                    + safeResultLabel(result.getProviderName());
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Subtitle matches" + (failedProviders > 0
                        ? " · " + failedProviders + " provider(s) unavailable" : "")
                        + (authenticationRequiredProviders > 0
                        ? " · sign-in required for " + authenticationRequiredProviders + " provider(s)" : "")
                        + (authenticationFailedProviders > 0
                        ? " · credentials rejected for " + authenticationFailedProviders + " provider(s)" : ""))
                .setItems(labels, (dialog, which) -> loadOnlineSubtitleResult(source, results.get(which)))
                .setNegativeButton("Close", null)
                .show();
    }

    private void loadOnlineSubtitleResult(PlaybackRequest.Source source,
            SubtitleSearchGateway.SearchResult result) {
        if (request == null || source == null || result == null
                || !AccountManager.Companion.isActiveProfile(request.profileId)) return;
        showStatus("Loading subtitle files…");
        SubtitleSearchGateway.load(request.profileId, result.getProviderId(), result.getEntity(),
                new SubtitleSearchGateway.Callback() {
                    @Override public void onSearchComplete(List<SubtitleSearchGateway.SearchResult> ignored,
                            int failedProviders, int authenticationRequiredProviders,
                            int authenticationFailedProviders) { }
                    @Override public void onSubtitleLoaded(String providerId,
                            AbstractSubtitleEntities.SubtitleEntity entity,
                            List<SubtitleResource.SingleSubtitleResource> resources, boolean failed,
                            boolean authenticationFailed) {
                        main.post(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                showOnlineSubtitleResources(source, entity, resources, failed,
                                        authenticationFailed);
                            }
                        });
                    }
                });
    }

    private void showOnlineSubtitleResources(PlaybackRequest.Source source,
            AbstractSubtitleEntities.SubtitleEntity entity,
            List<SubtitleResource.SingleSubtitleResource> resources, boolean failed,
            boolean authenticationFailed) {
        hideStatus();
        if (request == null || source == null || !request.sources.contains(source)
                || !AccountManager.Companion.isActiveProfile(request.profileId)) return;
        List<SubtitleResource.SingleSubtitleResource> offered = resources == null
                ? Collections.emptyList() : resources;
        ArrayList<PlaybackRequest.Subtitle> additions = new ArrayList<>();
        int unsupported = 0;
        int unsafe = 0;
        int capped = 0;
        int slots = Math.max(0, 30 - source.subtitles.size());
        int limit = Math.min(offered.size(), MAX_ONLINE_SUBTITLE_RESOURCES);
        for (int index = 0; index < limit; index++) {
            SubtitleResource.SingleSubtitleResource resource = offered.get(index);
            if (!isSafeSubtitleResource(resource)) { unsafe++; continue; }
            String effectiveName = TextUtils.isEmpty(resource.getName())
                    ? entity.getName() : resource.getName();
            String mimeType = subtitleMimeType(resource.getUrl(), effectiveName,
                    supportedSubtitleContentType(resource.getHeaders()));
            if (mimeType == null) { unsupported++; continue; }
            if (additions.size() >= slots) { capped++; continue; }
            String language = safeSubtitleLanguage(entity.getLang());
            String id = "online-subtitle-" + UUID.randomUUID();
            try {
                additions.add(new PlaybackRequest.Subtitle(
                        id, safeResultLabel(effectiveName), language, resource.getUrl(),
                        mimeType, 0, resource.getHeaders()));
            } catch (RuntimeException invalidResource) {
                unsafe++;
            }
        }
        if (offered.size() > limit) capped += offered.size() - limit;
        if (additions.isEmpty()) {
            String message = authenticationFailed
                    ? "Saved subtitle credentials were rejected. Sign in again in Settings → Connections."
                    : failed ? "This provider could not load the selected subtitle."
                    : unsafe > 0 ? "Unsafe subtitle links were ignored."
                    : unsupported > 0 ? "Subtitle format unavailable for " + unsupported
                            + " file(s). Supported formats are VTT, SRT, TTML/XML, SSA, and ASS."
                    : capped > 0 ? "No subtitle tracks added: the track limit is reached."
                    : "No downloadable subtitle files were returned.";
            if (unsupported > 0 || capped > 0) {
                message += " Skipped " + unsupported + " unsupported, " + capped + " over the limit.";
            }
            showStatus(message);
            main.postDelayed(this::hideStatus, 3200L);
            return;
        }
        String selectedId = additions.get(0).id;
        try {
            int previousCount = source.subtitles.size();
            source.addSubtitles(additions);
            int added = source.subtitles.size() - previousCount;
            if (added <= 0) {
                showStatus("This link already has the maximum number of subtitles.");
                main.postDelayed(this::hideStatus, 2200L);
                return;
            }
            dialogSubtitleId = "external:" + selectedId;
            refreshSubtitleRows(source);
            showStatus("Added " + added + " subtitle track(s). Select Apply & play to use the first."
                    + (unsupported + unsafe + capped > 0
                    ? " Skipped " + unsupported + " unsupported, " + unsafe + " unsafe, "
                            + capped + " over the limit." : ""));
            main.postDelayed(this::hideStatus, 3400L);
        } catch (RuntimeException invalidResource) {
            showStatus("This subtitle result could not be added safely.");
            main.postDelayed(this::hideStatus, 2400L);
        }
    }

    private boolean isSafeSubtitleResource(SubtitleResource.SingleSubtitleResource resource) {
        if (resource == null || TextUtils.isEmpty(resource.getUrl())) return false;
        Uri uri = Uri.parse(resource.getUrl());
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return Origin.parse(resource.getUrl()) != null
                    && !isUnsafeCleartextMediaUri(resource.getUrl(), resource.getHeaders());
        }
        if (!"file".equalsIgnoreCase(scheme) || resource.getOrigin() != SubtitleOrigin.DOWNLOADED_FILE) {
            return false;
        }
        try {
            String cache = getCacheDir().getCanonicalPath() + java.io.File.separator;
            String path = new java.io.File(uri.getPath()).getCanonicalPath();
            return path.startsWith(cache);
        } catch (IOException | RuntimeException invalidFile) {
            return false;
        }
    }

    private void refreshSubtitleRows(PlaybackRequest.Source source) {
        if (providerSubtitleRows != null && source == dialogSource) {
            refillSubtitleRowsPreservingFocus(providerSubtitleRows, source,
                    providerSelectionCaption);
            if (providerSelectionCaption != null) {
                providerSelectionCaption.setText(providerDialogSelectionCaption(source,
                        dialogSubtitleId));
            }
        }
    }

    private static String safeResultLabel(String value) {
        String label = safeLabel(value);
        return label.length() > 120 ? label.substring(0, 117) + "…" : label;
    }

    private static String safeSubtitleLanguage(String value) {
        if (TextUtils.isEmpty(value) || value.length() > 32) return "";
        String candidate = value.trim().replace('_', '-');
        if (candidate.matches("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")) {
            Locale locale = Locale.forLanguageTag(candidate);
            return locale.getLanguage().isEmpty() ? "" : locale.toLanguageTag();
        }
        for (Locale locale : Locale.getAvailableLocales()) {
            if (!locale.getLanguage().isEmpty()
                    && (locale.getDisplayLanguage(Locale.ENGLISH).equalsIgnoreCase(candidate)
                    || locale.getDisplayLanguage(locale).equalsIgnoreCase(candidate))) {
                return locale.getLanguage();
            }
        }
        return "";
    }

    private void focusSubtitleChoices(LinearLayout rows) {
        View offChoice = null;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            if (!(child instanceof Button) || !child.isEnabled()) continue;
            if ("subtitle-off".equals(child.getTag())) {
                offChoice = child;
                continue;
            }
            Object tag = child.getTag();
            if (!(tag instanceof String) || !((String) tag).startsWith("subtitle-action")) {
                child.requestFocus();
                return;
            }
        }
        if (offChoice != null) offChoice.requestFocus();
    }

    private boolean hasSubtitleId(PlaybackRequest.Source source, String id) {
        for (PlaybackRequest.Subtitle subtitle : source.subtitles) if (subtitle.id.equals(id)) return true;
        return false;
    }

    private boolean hasLoadedSubtitleTrack(String choiceId) {
        if (player == null) return false;
        for (TrackChoice choice : getTrackChoices(C.TRACK_TYPE_TEXT)) {
            if (choice.choiceId.equals(choiceId)) return true;
        }
        return false;
    }

    private PlaybackRequest.AudioTrack findAudioTrack(PlaybackRequest.Source source, String id) {
        if (source == null || id == null || id.isEmpty()) return null;
        for (PlaybackRequest.AudioTrack track : source.audioTracks) {
            if (track.id.equals(id)) return track;
        }
        return null;
    }

    private boolean isUnsafeCleartextMediaUri(String uri, Map<String, String> headers) {
        Origin origin = Origin.parse(uri);
        return origin != null && "http".equals(origin.scheme)
                && ((headers != null && !headers.isEmpty()) || hasCleartextQuery(uri));
    }

    private void resetAudioSelectionOverrides() {
        if (player == null) return;
        nativeAudioTrackSelected = false;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .build());
    }

    private void resetVideoSelectionOverrides() {
        pendingVideoTrackSelection = false;
        pendingVideoTrackGroupId = "";
        pendingVideoTrackIndex = -1;
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .build());
    }

    /** Applies a selected external file as the sole audio track while retaining the video source. */
    private void applyPendingAudioTrackSelection(boolean ready) {
        if (player == null) return;
        if (pendingVideoTrackSelection && !pendingVideoTrackGroupId.isEmpty()
                && (ready || player.getPlaybackState() == Player.STATE_READY)) {
            for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                if (group.getType() != C.TRACK_TYPE_VIDEO
                        || !pendingVideoTrackGroupId.equals(group.getMediaTrackGroup().id)
                        || pendingVideoTrackIndex < 0
                        || pendingVideoTrackIndex >= group.length
                        || !group.isTrackSupported(pendingVideoTrackIndex)) continue;
                TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                        .addOverride(new TrackSelectionOverride(group.getMediaTrackGroup(),
                                Collections.singletonList(pendingVideoTrackIndex)));
                player.setTrackSelectionParameters(builder.build());
                pendingVideoTrackSelection = false;
                pendingVideoTrackGroupId = "";
                pendingVideoTrackIndex = -1;
                break;
            }
        }
        if (pendingExternalAudioTrackSelection) {
            Tracks.Group external = null;
            for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                if (group.getType() == C.TRACK_TYPE_AUDIO) external = group;
            }
            int selectedTrack = -1;
            if (external != null) {
                for (int i = 0; i < external.length; i++) {
                    if (external.isTrackSupported(i)) { selectedTrack = i; break; }
                }
            }
            if (external != null && selectedTrack >= 0) {
                TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false);
                for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                    if (group.getType() == C.TRACK_TYPE_AUDIO
                            && group.getMediaTrackGroup() != external.getMediaTrackGroup()) {
                        builder.addOverride(new TrackSelectionOverride(
                                group.getMediaTrackGroup(), Collections.emptyList()));
                    }
                }
                builder.addOverride(new TrackSelectionOverride(
                        external.getMediaTrackGroup(), Collections.singletonList(selectedTrack)));
                player.setTrackSelectionParameters(builder.build());
                externalAudioTrackGroup = external;
                pendingExternalAudioTrackSelection = false;
            } else if (ready) {
                boolean playWhenReady = player.getPlayWhenReady();
                long resumePositionMs = safeCurrentPositionForSourceChange();
                selectedExternalAudioTrackId = "";
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = false;
                showStatus("External audio is unavailable; continuing with video audio.");
                loadSource(currentSource, resumePositionMs, playWhenReady);
                return;
            }
        }
        if (pendingNativeAudioTrackSelection && !pendingNativeAudioGroupId.isEmpty()) {
            for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                if (group.getType() != C.TRACK_TYPE_AUDIO
                        || !pendingNativeAudioGroupId.equals(group.getMediaTrackGroup().id)
                        || pendingNativeAudioTrackIndex < 0
                        || pendingNativeAudioTrackIndex >= group.length
                        || !group.isTrackSupported(pendingNativeAudioTrackIndex)) continue;
                TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .addOverride(new TrackSelectionOverride(group.getMediaTrackGroup(),
                                Collections.singletonList(pendingNativeAudioTrackIndex)));
                player.setTrackSelectionParameters(builder.build());
                pendingNativeAudioTrackSelection = false;
                pendingNativeAudioGroupId = "";
                pendingNativeAudioTrackIndex = -1;
                break;
            }
        }
    }

    private void openAudioTracksDialog() {
        main.removeCallbacks(hideControlsTask);
        if (player == null || currentSource == null) return;
        if (audioTracksDialog != null && audioTracksDialog.isShowing()) {
            audioTracksDialog.dismiss();
        }
        List<TrackChoice> video = getTrackChoices(C.TRACK_TYPE_VIDEO);
        List<TrackChoice> audio = getTrackChoices(C.TRACK_TYPE_AUDIO);
        ArrayList<PlaybackRequest.AudioTrack> externalAudio = new ArrayList<>();
        for (PlaybackRequest.AudioTrack track : currentSource.audioTracks) {
            if (isUnsafeCleartextMediaUri(track.uri, track.headers)) continue;
            externalAudio.add(track);
        }

        int selectedVideo = selectedTrackOverrideIndex(C.TRACK_TYPE_VIDEO, video);
        int selectedAudio = 0;
        if (!selectedExternalAudioTrackId.isEmpty()) {
            for (int i = 0; i < externalAudio.size(); i++) {
                if (selectedExternalAudioTrackId.equals(externalAudio.get(i).id)) {
                    selectedAudio = audio.size() + i + 1;
                    break;
                }
            }
        } else {
            for (int i = 0; i < audio.size(); i++) if (audio.get(i).selected) selectedAudio = i + 1;
        }

        final int[] pendingVideo = {selectedVideo};
        final int[] pendingAudio = {selectedAudio};
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(18), dp(8), dp(18), dp(8));

        RadioGroup videoGroup = new RadioGroup(this);
        videoGroup.setOrientation(RadioGroup.VERTICAL);
        videoGroup.setTag("tracks-video");
        rows.addView(text("VIDEO", 12, TEAL, true),
                marginParams(-1, -2, 0, dp(8), 0, dp(3)));
        addTrackRadio(videoGroup, "tracks-video:automatic", "Automatic", 0, selectedVideo,
                () -> pendingVideo[0] = 0);
        for (int i = 0; i < video.size(); i++) {
            final int option = i + 1;
            TrackChoice choice = video.get(i);
            String label = choice.name + (choice.detail.isEmpty() ? "" : " · " + choice.detail);
            addTrackRadio(videoGroup, "tracks-video:" + choice.choiceId, label, option,
                    selectedVideo, () -> pendingVideo[0] = option);
        }
        if (video.isEmpty()) rows.addView(text("No supported video renditions reported", 14, MUTED, false),
                marginParams(-1, dp(44), dp(8), 0, 0, dp(4)));
        rows.addView(videoGroup, new LinearLayout.LayoutParams(-1, -2));

        RadioGroup audioGroup = new RadioGroup(this);
        audioGroup.setOrientation(RadioGroup.VERTICAL);
        audioGroup.setTag("tracks-audio");
        rows.addView(text("AUDIO", 12, TEAL, true),
                marginParams(-1, -2, 0, dp(14), 0, dp(3)));
        addTrackRadio(audioGroup, "tracks-audio:automatic", "Automatic", 0, selectedAudio,
                () -> pendingAudio[0] = 0);
        for (int i = 0; i < audio.size(); i++) {
            final int option = i + 1;
            TrackChoice choice = audio.get(i);
            String label = choice.name + (choice.detail.isEmpty() ? "" : " · " + choice.detail);
            addTrackRadio(audioGroup, "tracks-audio:" + choice.choiceId, label, option,
                    selectedAudio, () -> pendingAudio[0] = option);
        }
        for (int i = 0; i < externalAudio.size(); i++) {
            final int option = audio.size() + i + 1;
            addTrackRadio(audioGroup, "tracks-audio:external:" + externalAudio.get(i).id,
                    "External audio track " + (i + 1), option, selectedAudio,
                    () -> pendingAudio[0] = option);
        }
        if (audio.isEmpty() && externalAudio.isEmpty()) {
            rows.addView(text("No alternate audio tracks reported by this source", 14, MUTED, false),
                    marginParams(-1, dp(44), dp(8), 0, 0, dp(4)));
        }
        rows.addView(audioGroup, new LinearLayout.LayoutParams(-1, -2));

        BoundedTrackScrollView scroll = new BoundedTrackScrollView(this,
                Math.min(dp(520), Math.round(getResources().getDisplayMetrics().heightPixels * 0.60f)));
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(rows, new ScrollView.LayoutParams(-1, -2));
        android.app.AlertDialog trackDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Tracks")
                .setView(scroll)
                .setPositiveButton("Apply", (dialog, which) -> {
                    boolean audioReloadsSource = audioSelectionReloadsSource(
                            pendingAudio[0], audio, externalAudio);
                    applyVideoTrackChoice(pendingVideo[0], video, audioReloadsSource);
                    applyAudioTrackChoice(pendingAudio[0], audio, externalAudio);
                    setControlsVisible(false);
                })
                .setNegativeButton("Close", (dialog, which) -> setControlsVisible(true))
                .create();
        audioTracksDialog = trackDialog;
        trackDialog.setOnShowListener(dialog -> configureTrackDialogFocus(
                trackDialog, scroll, videoGroup, audioGroup));
        trackDialog.setOnDismissListener(d -> {
            if (audioTracksDialog == trackDialog) audioTracksDialog = null;
            scheduleControlsHide();
        });
        trackDialog.show();
    }

    private int selectedTrackOverrideIndex(int trackType, List<TrackChoice> choices) {
        if (player == null) return 0;
        for (TrackSelectionOverride override : player.getTrackSelectionParameters().overrides.values()) {
            if (override.getType() != trackType) continue;
            for (int i = 0; i < choices.size(); i++) {
                TrackChoice choice = choices.get(i);
                if (choice.group.getMediaTrackGroup().equals(override.mediaTrackGroup)
                        && override.trackIndices.contains(choice.trackIndex)) return i + 1;
            }
        }
        return 0;
    }

    private void addTrackRadio(RadioGroup group, String tag, String label, int option,
            int selected, Runnable onClick) {
        RadioButton choice = new RadioButton(this);
        choice.setId(View.generateViewId());
        choice.setTag(tag);
        choice.setText(label);
        choice.setTextSize(15);
        choice.setTextColor(TEXT);
        choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        choice.setPadding(dp(8), 0, dp(12), 0);
        choice.setMinHeight(dp(48));
        choice.setSingleLine(true);
        choice.setEllipsize(TextUtils.TruncateAt.END);
        choice.setButtonTintList(new ColorStateList(
                new int[][] {new int[] {android.R.attr.state_checked}, new int[0]},
                new int[] {TEAL, MUTED}));
        choice.setContentDescription(label);
        choice.setOnFocusChangeListener((view, focused) -> view.setBackground(
                roundRect(focused ? SURFACE_HI : Color.TRANSPARENT, dp(4))));
        choice.setOnClickListener(view -> onClick.run());
        group.addView(choice, new RadioGroup.LayoutParams(-1, dp(48)));
        if (option == selected) choice.setChecked(true);
    }

    private void configureTrackDialogFocus(android.app.AlertDialog dialog, ScrollView scroll,
            RadioGroup videoGroup, RadioGroup audioGroup) {
        if (!television) return;
        Button apply = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        RadioButton lastVideo = videoGroup.getChildCount() == 0 ? null
                : (RadioButton) videoGroup.getChildAt(videoGroup.getChildCount() - 1);
        RadioButton firstAudio = audioGroup.getChildCount() == 0 ? null
                : (RadioButton) audioGroup.getChildAt(0);
        RadioButton lastAudio = audioGroup.getChildCount() == 0 ? null
                : (RadioButton) audioGroup.getChildAt(audioGroup.getChildCount() - 1);
        if (lastVideo != null && firstAudio != null) lastVideo.setNextFocusDownId(firstAudio.getId());
        if (lastAudio != null && apply != null) lastAudio.setNextFocusDownId(apply.getId());
        RadioButton initial = videoGroup.findViewById(videoGroup.getCheckedRadioButtonId());
        if (initial == null && videoGroup.getChildCount() > 0) {
            initial = (RadioButton) videoGroup.getChildAt(0);
        }
        if (initial == null && audioGroup.getChildCount() > 0) {
            initial = (RadioButton) audioGroup.getChildAt(0);
        }
        if (initial != null) {
            initial.requestFocus();
            scroll.smoothScrollTo(0, initial.getTop());
        }
    }

    private boolean audioSelectionReloadsSource(int selection, List<TrackChoice> choices,
            List<PlaybackRequest.AudioTrack> externalAudio) {
        if (selection == 0) return !selectedExternalAudioTrackId.isEmpty();
        if (selection <= choices.size()) return !selectedExternalAudioTrackId.isEmpty();
        int externalIndex = selection - choices.size() - 1;
        return externalIndex >= 0 && externalIndex < externalAudio.size()
                && !externalAudio.get(externalIndex).id.equals(selectedExternalAudioTrackId);
    }

    private void applyVideoTrackChoice(int selection, List<TrackChoice> choices,
            boolean audioReloadsSource) {
        if (player == null) return;
        TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false);
        if (selection <= 0 || selection > choices.size()) {
            pendingVideoTrackSelection = false;
            pendingVideoTrackGroupId = "";
            pendingVideoTrackIndex = -1;
            player.setTrackSelectionParameters(builder.build());
            return;
        }
        TrackChoice choice = choices.get(selection - 1);
        builder.addOverride(new TrackSelectionOverride(choice.group.getMediaTrackGroup(),
                Collections.singletonList(choice.trackIndex)));
        player.setTrackSelectionParameters(builder.build());
        pendingVideoTrackSelection = audioReloadsSource;
        pendingVideoTrackGroupId = pendingVideoTrackSelection
                ? choice.group.getMediaTrackGroup().id : "";
        pendingVideoTrackIndex = pendingVideoTrackSelection ? choice.trackIndex : -1;
    }

    private void applyAudioTrackChoice(int selection, List<TrackChoice> choices,
            List<PlaybackRequest.AudioTrack> externalAudio) {
        if (player == null || currentSource == null) return;
        boolean playWhenReady = player.getPlayWhenReady();
        long resumePositionMs = safeCurrentPositionForSourceChange();
        if (selection == 0) {
            if (!selectedExternalAudioTrackId.isEmpty()) {
                selectedExternalAudioTrackId = "";
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = false;
                pendingNativeAudioTrackSelection = false;
                pendingNativeAudioGroupId = "";
                pendingNativeAudioTrackIndex = -1;
                nativeAudioTrackSelected = false;
                resetAudioSelectionOverrides();
                loadSource(currentSource, resumePositionMs, playWhenReady);
            } else {
                nativeAudioTrackSelected = false;
                TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false);
                player.setTrackSelectionParameters(builder.build());
            }
        } else if (selection <= choices.size()) {
            TrackChoice choice = choices.get(selection - 1);
            TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false);
            if (!selectedExternalAudioTrackId.isEmpty()) {
                for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
                    if (group.getType() == C.TRACK_TYPE_AUDIO
                            && group.getMediaTrackGroup() != choice.group.getMediaTrackGroup()) {
                        builder.addOverride(new TrackSelectionOverride(
                                group.getMediaTrackGroup(), Collections.emptyList()));
                    }
                }
                pendingNativeAudioGroupId = choice.group.getMediaTrackGroup().id;
                pendingNativeAudioTrackIndex = choice.trackIndex;
                pendingNativeAudioTrackSelection = !pendingNativeAudioGroupId.isEmpty();
                nativeAudioTrackSelected = true;
                selectedExternalAudioTrackId = "";
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = false;
                builder.addOverride(new TrackSelectionOverride(
                        choice.group.getMediaTrackGroup(), Collections.singletonList(choice.trackIndex)));
                player.setTrackSelectionParameters(builder.build());
                loadSource(currentSource, resumePositionMs, playWhenReady);
            } else {
                nativeAudioTrackSelected = true;
                builder.addOverride(new TrackSelectionOverride(choice.group.getMediaTrackGroup(),
                        Collections.singletonList(choice.trackIndex)));
                player.setTrackSelectionParameters(builder.build());
            }
        } else if (selection <= choices.size() + externalAudio.size()) {
            PlaybackRequest.AudioTrack track = externalAudio.get(selection - choices.size() - 1);
            if (!track.id.equals(selectedExternalAudioTrackId)) {
                selectedExternalAudioTrackId = track.id;
                externalAudioTrackGroup = null;
                pendingExternalAudioTrackSelection = true;
                pendingNativeAudioTrackSelection = false;
                pendingNativeAudioGroupId = "";
                pendingNativeAudioTrackIndex = -1;
                nativeAudioTrackSelected = false;
                loadSource(currentSource, resumePositionMs, playWhenReady);
            }
        }
    }

    private List<TrackChoice> getTrackChoices(int trackType) {
        ArrayList<TrackChoice> result = new ArrayList<>();
        if (player == null) return result;
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (group.getType() != trackType) continue;
            if (trackType == C.TRACK_TYPE_AUDIO && externalAudioTrackGroup != null
                    && group.getMediaTrackGroup() == externalAudioTrackGroup.getMediaTrackGroup()) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format format = group.getTrackFormat(i);
                String name = trackType == C.TRACK_TYPE_VIDEO
                        ? videoTrackQualityLabel(format, i + 1)
                        : (!isEmpty(format.label) ? safeLabel(format.label)
                                : (!isEmpty(format.language) ? format.language
                                        : trackType == C.TRACK_TYPE_TEXT ? "Subtitle" : "Audio track"));
                String rawName = name;
                String detail = trackType == C.TRACK_TYPE_AUDIO
                        ? audioDetail(format) : trackType == C.TRACK_TYPE_VIDEO
                                ? videoTrackDetail(format, rawName)
                                : (!isEmpty(format.language) ? format.language : "");
                String id = !isEmpty(format.id) ? format.id : rawName + ":" + i;
                String choiceId;
                if (trackType == C.TRACK_TYPE_TEXT) {
                    String externalId = findExternalSubtitleId(id, format.label);
                    choiceId = externalId == null ? "track:" + id : "external:" + externalId;
                    name = SubtitleDisplayNameFormatter.format(format.language, rawName,
                            (format.selectionFlags & C.SELECTION_FLAG_FORCED) != 0,
                            (format.roleFlags & C.ROLE_FLAG_CAPTION) != 0, i + 1);
                } else if (trackType == C.TRACK_TYPE_VIDEO) {
                    choiceId = "video:" + group.getMediaTrackGroup().id + ":" + id + ":" + i;
                } else {
                    choiceId = "audio:" + id;
                }
                result.add(new TrackChoice(choiceId, name, detail, group, i, group.isTrackSelected(i)));
            }
        }
        if (trackType == C.TRACK_TYPE_VIDEO || trackType == C.TRACK_TYPE_AUDIO) {
            result.sort((left, right) -> compareTrackChoices(left, right, trackType));
        }
        return result;
    }

    private String videoTrackQualityLabel(Format format, int ordinal) {
        if (format.height > 0) {
            String quality = format.height + "p";
            if (format.height >= 2160) quality += " · 4K";
            return quality;
        }
        if (!isEmpty(format.label)) return safeLabel(format.label);
        if (format.width > 0) return format.width + " px wide";
        return "Video track " + ordinal;
    }

    private String videoTrackDetail(Format format, String qualityLabel) {
        ArrayList<String> details = new ArrayList<>(3);
        if (format.width > 0 && format.height > 0) {
            details.add(format.width + "×" + format.height);
        }
        if (format.frameRate > 0f) {
            details.add(String.format(Locale.ROOT, "%.0f fps", format.frameRate));
        }
        if (!isEmpty(format.label)
                && !format.label.toLowerCase(Locale.ROOT).contains(qualityLabel.toLowerCase(Locale.ROOT))) {
            details.add(safeLabel(format.label));
        }
        return TextUtils.join(" · ", details);
    }

    private int compareTrackChoices(TrackChoice left, TrackChoice right, int trackType) {
        Format leftFormat = left.group.getTrackFormat(left.trackIndex);
        Format rightFormat = right.group.getTrackFormat(right.trackIndex);
        int compared;
        if (trackType == C.TRACK_TYPE_VIDEO) {
            compared = Integer.compare(rightFormat.height, leftFormat.height);
            if (compared == 0) compared = Integer.compare(rightFormat.width, leftFormat.width);
            if (compared == 0) compared = Integer.compare(rightFormat.bitrate, leftFormat.bitrate);
        } else {
            compared = left.name.compareToIgnoreCase(right.name);
            if (compared == 0) compared = left.detail.compareToIgnoreCase(right.detail);
        }
        if (compared == 0) compared = left.name.compareToIgnoreCase(right.name);
        if (compared == 0) compared = left.detail.compareToIgnoreCase(right.detail);
        if (compared == 0) compared = left.group.getMediaTrackGroup().id
                .compareTo(right.group.getMediaTrackGroup().id);
        if (compared == 0) compared = left.choiceId.compareTo(right.choiceId);
        if (compared == 0) compared = Integer.compare(left.trackIndex, right.trackIndex);
        return compared;
    }

    private void applySubtitleChoice(String choiceId) {
        manualSubtitleChoiceMade = true;
        automaticSubtitleSelectionApplied = true;
        if (choiceId == null || choiceId.isEmpty()) {
            if (!pendingSubtitleId.isEmpty()) selectedSubtitleId = pendingSubtitleId;
            pendingSubtitleId = "";
            subtitlesEnabled = false;
            TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
            player.setTrackSelectionParameters(builder.build());
            updateCaptionsButton();
            updateSubtitleCaptionInfo();
            return;
        }
        selectedSubtitleId = choiceId;
        pendingSubtitleId = choiceId;
        subtitlesEnabled = false;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
        updateCaptionsButton();
        updateSubtitleCaptionInfo();
        selectSubtitleAfterLoad(selectedSubtitleId);
    }

    private void applySubtitleDefaultsIfNeeded() {
        if (player == null || request == null || currentSource == null
                || player.getPlaybackState() != Player.STATE_READY
                || automaticSubtitleSelectionApplied || manualSubtitleChoiceMade
                || !pendingSubtitleId.isEmpty()) return;

        String languageChoice = SubtitlePreferences.languageChoice(this, request.profileId);
        if (SubtitleDefaults.NONE.equals(languageChoice)) {
            automaticSubtitleSelectionApplied = true;
            return;
        }
        List<TrackChoice> choices = getTrackChoices(C.TRACK_TYPE_TEXT);
        if (choices.isEmpty()) return;
        String preferredLanguage = SubtitleDefaults.AUTO.equals(languageChoice)
                ? Locale.getDefault().toLanguageTag() : languageChoice;
        ArrayList<String> languages = new ArrayList<>(choices.size());
        for (TrackChoice choice : choices) languages.add(choice.detail);
        int selectedIndex = SubtitleDefaults.findMatchingTrack(preferredLanguage, languages);
        automaticSubtitleSelectionApplied = true;
        if (selectedIndex >= 0) {
            selectSubtitleAfterLoad(choices.get(selectedIndex).choiceId);
        }
    }

    private boolean hasAvailableSubtitles(PlaybackRequest.Source source) {
        if (source == null) return false;
        if (!source.subtitles.isEmpty()) return true;
        return source == currentSource && !getTrackChoices(C.TRACK_TYPE_TEXT).isEmpty();
    }

    private void toggleSubtitles() {
        if (player == null || currentSource == null) return;
        if (subtitlesEnabled || !pendingSubtitleId.isEmpty()) {
            applySubtitleChoice("");
            return;
        }
        if (!selectedSubtitleId.isEmpty()) {
            selectSubtitleAfterLoad(selectedSubtitleId);
            updateCaptionsButton();
            return;
        }
        if (!hasAvailableSubtitles(currentSource)) {
            showStatus("No captions available.");
            main.postDelayed(this::hideStatus, 2200L);
            return;
        }
        showStatus("Choose a subtitle in Sources first.");
        main.postDelayed(this::hideStatus, 2200L);
    }

    private String findExternalSubtitleId(String formatId, String formatLabel) {
        if (currentSource == null) return null;
        for (PlaybackRequest.Subtitle subtitle : currentSource.subtitles) {
            if ((!isEmpty(formatId) && formatId.equals(subtitle.id))
                    || (!isEmpty(formatLabel) && formatLabel.equals(subtitle.label))) return subtitle.id;
        }
        return null;
    }

    private void selectSubtitleAfterLoad(String choiceId) {
        if (player == null || choiceId == null || choiceId.isEmpty()) return;
        if (player.getPlaybackState() != Player.STATE_READY) {
            selectedSubtitleId = choiceId;
            pendingSubtitleId = choiceId;
            subtitlesEnabled = false;
            updateCaptionsButton();
            updateSubtitleCaptionInfo();
            return;
        }
        String expected = choiceId.startsWith("external:") ? choiceId.substring("external:".length())
                : choiceId.startsWith("track:") ? choiceId.substring("track:".length()) : choiceId;
        TrackChoice selected = null;
        for (TrackChoice choice : getTrackChoices(C.TRACK_TYPE_TEXT)) {
            if (choice.choiceId.equals(choiceId) || choice.choiceId.endsWith(expected)) {
                selected = choice;
                break;
            }
        }
        pendingSubtitleId = "";
        if (selected == null) {
            selectedSubtitleId = "";
            subtitlesEnabled = false;
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
            updateCaptionsButton();
            updateSubtitleCaptionInfo();
            if (statusView != null && root != null) {
                showStatus("That subtitle is unavailable for this link.");
                main.postDelayed(this::hideStatus, 2200L);
            }
            return;
        }
        selectedSubtitleId = selected.choiceId;
        subtitlesEnabled = true;
        if (selectedSubtitleId.startsWith("external:")) {
            showUnrecognizedProviderSubtitleIfNeeded(
                    currentSource == null ? "" : currentSource.id,
                    selectedSubtitleId.substring("external:".length()));
        }
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .addOverride(new TrackSelectionOverride(selected.group.getMediaTrackGroup(),
                        Collections.singletonList(selected.trackIndex))).build());
        updateCaptionsButton();
        updateSubtitleCaptionInfo();
    }

    /** Loads optional provider-independent skip intervals and keeps provider intervals intact. */
    private void requestDiscoveredSkipSegments() {
        int generation = ++skipSegmentLookupGeneration;
        if (skipSegmentLookupTask != null) skipSegmentLookupTask.cancel(true);
        skipSegmentLookupTask = null;
        if (request == null || request.ephemeral) {
            activeSkipSegments = Collections.emptyList();
            discoveredSkipSegments = Collections.emptyList();
            skipSegmentLookupWaitingForDuration = false;
            return;
        }
        activeSkipSegments = request.skipSegments;
        discoveredSkipSegments = Collections.emptyList();
        int malId = request.media == null ? 0 : request.media.malId;
        if (malId > 0) {
            skipSegmentLookupWaitingForDuration = false;
            if (request.episode.number < 1 || request.episode.number > 9999
                    || isLivePlayback()) return;
            long durationMs = player == null ? 0L : player.getDuration();
            if (durationMs <= 0L) {
                skipSegmentLookupWaitingForDuration = true;
                return;
            }
            skipSegmentLookupTask = SkipSegmentDiscovery.fetchAniSkip(malId,
                    request.episode.number, durationMs, main::post, segments -> {
                        applyDiscoveredSkipSegments(generation, segments);
                    });
            return;
        }

        skipSegmentLookupWaitingForDuration = false;
        String imdbId = request.media == null ? "" : request.media.imdbId;
        if (TextUtils.isEmpty(imdbId)) return;
        skipSegmentLookupTask = SkipSegmentDiscovery.fetch(imdbId, request.media.mediaType,
                request.episode.season, request.episode.number, main::post, segments ->
                        applyDiscoveredSkipSegments(generation, segments));
    }

    private void applyDiscoveredSkipSegments(int generation,
            List<PlaybackRequest.SkipSegment> segments) {
        if (generation != skipSegmentLookupGeneration || request == null
                || isFinishing() || isDestroyed()) return;
        skipSegmentLookupTask = null;
        discoveredSkipSegments = segments == null
                ? Collections.emptyList() : segments;
        updateTimeAndPrompts();
        scheduleTimelineRefresh();
    }

    private static List<PlaybackRequest.SkipSegment> mergeSkipSegments(
            List<PlaybackRequest.SkipSegment> providerSegments,
            List<PlaybackRequest.SkipSegment> discoveredSegments, long durationMs) {
        return SkipSegmentMerger.merge(providerSegments, discoveredSegments, durationMs);
    }

    private static boolean isValidSkipSegmentTiming(PlaybackRequest.SkipSegment segment,
            long durationMs) {
        return SkipSegmentMerger.isValidTiming(segment, durationMs);
    }

    private void activatePrompt() {
        if (request == null || player == null || activePromptId.isEmpty()
                || queuedEpisodeResolution != null) return;
        if (activePromptId.startsWith("skip:")) {
            final boolean restoreTransportFocus = television;
            String id = activePromptId.substring("skip:".length());
            for (PlaybackRequest.SkipSegment segment : activeSkipSegments) if (segment.id.equals(id)) {
                long durationMs = player.getDuration();
                if (!isValidSkipSegmentTiming(segment, durationMs)) {
                    updateTimeAndPrompts();
                    return;
                }
                player.seekTo(segment.endMs);
                saveProgress();
                sendObserverProgress();
                activePromptId = "";
                updateTimeAndPrompts();
                // A seek may synchronously dispatch player callbacks that change
                // overlay visibility. Transfer focus after those updates, not before.
                if (restoreTransportFocus) focusPlayPauseFromPrompt();
                scheduleTimelineRefresh();
                return;
            }
        } else if (activePromptId.equals("next") && !request.queue.isEmpty()) {
            onCurrentItemEnded(true);
        }
    }

    private void updateTimeAndPrompts() {
        if (player == null || request == null) return;
        long position = Math.max(0L, player.getCurrentPosition());
        long duration = player.getDuration();
        if (duration < 0L) duration = 0L;
        activeSkipSegments = mergeSkipSegments(request.skipSegments,
                discoveredSkipSegments, duration);
        if (!seeking && !seekBar.isAccessibilityFocused()) {
            int progress = duration > 0L
                    ? (int) Math.min(10_000L, position * 10_000L / duration) : 0;
            if (seekBar.getProgress() != progress) seekBar.setProgress(progress);
        }
        currentTimeView.setText(television ? formatTime(position)
                : formatPhoneTime(seeking ? seekPreviewTargetMs : position));
        durationView.setText(duration > 0L ? (television ? formatTime(duration) : formatPhoneTime(duration)) : "--:--");

        PlaybackRequest.SkipSegment prompt = null;
        for (PlaybackRequest.SkipSegment segment : activeSkipSegments) {
            if (position >= segment.startMs && position < segment.endMs) {
                prompt = segment;
                break;
            }
        }
        if (prompt != null) {
            activePromptId = "skip:" + prompt.id;
            promptButton.setText(safeLabel(prompt.label));
            promptButton.setVisibility(View.VISIBLE);
        } else if (!request.queue.isEmpty() && duration > 0L && position >= duration - 60_000L) {
            activePromptId = "next";
            promptButton.setText(getString(R.string.player_next_episode_prompt,
                    safeLabel(request.queue.get(0).episode.title.isEmpty()
                            ? request.queue.get(0).media.title
                            : request.queue.get(0).episode.title)));
            promptButton.setVisibility(View.VISIBLE);
        } else {
            boolean focusedPrompt = television && promptButton.hasFocus();
            activePromptId = "";
            // Move focus before hiding a focused child so Android does not
            // select an unrelated fallback. Complete synchronously after hide
            // if the first request could not succeed; never queue stale focus.
            if (focusedPrompt && controlsVisible) focusPlayPauseFromPrompt();
            promptButton.setVisibility(View.GONE);
            if (focusedPrompt && (playPauseButton == null || !playPauseButton.hasFocus())) {
                focusPlayPauseFromPrompt();
            }
        }
        promptButton.setEnabled(queuedEpisodeResolution == null);
    }

    private void focusPlayPauseFromPrompt() {
        if (!television || root == null || playPauseButton == null || hasOpenDialog()
                || isFinishing() || isDestroyed() || isActuallyInPictureInPicture()) return;
        if (!controlsVisible) setControlsVisible(true);
        if (playPauseButton.isShown() && playPauseButton.isEnabled()
                && playPauseButton.isFocusable()) {
            playPauseButton.requestFocus();
        }
    }

    private void updateSeekPreviewTarget(int progress) {
        if (seekPreviewBlock == null || seekTargetTimeView == null || player == null) return;
        long duration = player.getDuration();
        if (duration <= 0L) {
            seekPreviewTargetMs = 0L;
            seekTargetTimeView.setText("--:--");
            seekPreviewBlock.setVisibility(View.VISIBLE);
            return;
        }
        seekPreviewBlock.position();
        seekPreviewTargetMs = Math.max(0L,
                Math.min(duration, (long) (duration * (progress / 10_000d))));
        String targetTime = formatPhoneTime(seekPreviewTargetMs);
        seekTargetTimeView.setText(targetTime);
        currentTimeView.setText(targetTime);
        seekPreviewBlock.setVisibility(View.VISIBLE);
        scheduleSeekPreviewFrameRequest();
    }

    private void scheduleSeekPreviewFrameRequest() {
        if (!isSeekFramePreviewEligible() || seekPreviewFramesUnavailable) return;
        long now = SystemClock.elapsedRealtime();
        long remaining = 350L - (now - lastSeekFrameRequestElapsedMs);
        if (remaining <= 0L) {
            requestSeekPreviewFrame();
            return;
        }
        if (seekPreviewFrameTask != null) return;
        seekPreviewFrameTask = () -> {
            seekPreviewFrameTask = null;
            requestSeekPreviewFrame();
        };
        main.postDelayed(seekPreviewFrameTask, remaining);
    }

    @UnstableApi
    private void requestSeekPreviewFrame() {
        if (!seeking || !isSeekFramePreviewEligible() || seekPreviewFramesUnavailable) return;
        String sourceKey = seekFramePreviewSourceKey();
        if (seekPreviewFrameExtractor == null || !TextUtils.equals(sourceKey, seekPreviewSourceKey)) {
            closeSeekPreviewFrameExtractor();
            try {
                MediaItem item = new MediaItem.Builder()
                        .setUri(currentSource.uri)
                        .setMimeType(MimeTypes.VIDEO_MP4)
                        .setMediaId("seek-preview:" + currentSource.id)
                        .build();
                seekPreviewFrameExtractor = new FrameExtractor.Builder(this, item)
                        .setSeekParameters(SeekParameters.CLOSEST_SYNC)
                        .setEffects(Collections.singletonList(Presentation.createForHeight(
                                Math.max(180, dp(90)))))
                        .build();
                seekPreviewSourceKey = sourceKey;
            } catch (RuntimeException unsupported) {
                seekPreviewFramesUnavailable = true;
                clearSeekPreviewBitmap();
                return;
            }
        }

        if (seekPreviewFrameFuture != null) seekPreviewFrameFuture.cancel(false);
        final int generation = ++seekPreviewGeneration;
        final String requestedSourceKey = sourceKey;
        final ListenableFuture<FrameExtractor.Frame> future;
        try {
            future = seekPreviewFrameExtractor.getFrame(seekPreviewTargetMs);
            seekPreviewFrameFuture = future;
            lastSeekFrameRequestElapsedMs = SystemClock.elapsedRealtime();
        } catch (RuntimeException unsupported) {
            seekPreviewFramesUnavailable = true;
            clearSeekPreviewBitmap();
            return;
        }
        future.addListener(() -> {
            FrameExtractor.Frame frame = null;
            try {
                frame = future.get();
            } catch (Exception failed) {
                if (generation == seekPreviewGeneration) {
                    seekPreviewFramesUnavailable = true;
                    seekPreviewFrameFuture = null;
                    clearSeekPreviewBitmap();
                }
                return;
            }
            if (generation != seekPreviewGeneration || !seeking
                    || !TextUtils.equals(requestedSourceKey, seekFramePreviewSourceKey())
                    || isFinishing() || isDestroyed()) {
                recycleBitmap(frame.bitmap);
                return;
            }
            seekPreviewFrameFuture = null;
            replaceSeekPreviewBitmap(frame.bitmap);
        }, command -> main.post(command));
    }

    private boolean isSeekFramePreviewEligible() {
        if (television || request == null || player == null || currentSource == null
                || player.getDuration() <= 0L || isLivePlayback()
                || !currentSource.headers.isEmpty() || currentSource.cs3PlaybackHooks != null
                || isLoopbackTorrentStreamUrl(currentSource.uri)) return false;
        String mimeType = currentSource.mimeType.toLowerCase(Locale.ROOT);
        if (!mimeType.isEmpty() && !MimeTypes.VIDEO_MP4.equals(mimeType)) return false;
        Uri uri;
        try {
            uri = Uri.parse(currentSource.uri);
        } catch (RuntimeException invalidUri) {
            return false;
        }
        String scheme = uri.getScheme();
        String path = uri.getPath();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || !TextUtils.isEmpty(uri.getQuery()) || !TextUtils.isEmpty(uri.getUserInfo())
                || !TextUtils.isEmpty(uri.getFragment()) || TextUtils.isEmpty(path)
                || !path.toLowerCase(Locale.ROOT).endsWith(".mp4")) return false;
        MediaItem item = player.getCurrentMediaItem();
        if (item != null && item.localConfiguration != null
                && item.localConfiguration.drmConfiguration != null) return false;
        try {
            return request.providerHooksFor(currentSource) == null;
        } catch (RuntimeException hooksUnavailable) {
            return false;
        }
    }

    private String seekFramePreviewSourceKey() {
        if (request == null || currentSource == null) return "";
        return request.media.stableId + "\n" + request.episode.id + "\n" + currentSource.id;
    }

    private void finishSeekPreviewScrub() {
        if (seekPreviewFrameTask != null) main.removeCallbacks(seekPreviewFrameTask);
        seekPreviewFrameTask = null;
        seekPreviewGeneration++;
        if (seekPreviewFrameFuture != null) seekPreviewFrameFuture.cancel(false);
        seekPreviewFrameFuture = null;
        seeking = false;
        if (seekPreviewBlock != null) seekPreviewBlock.setVisibility(View.GONE);
        clearSeekPreviewBitmap();
    }

    private void resetSeekPreviewForSource() {
        if (seekPreviewFrameTask != null) main.removeCallbacks(seekPreviewFrameTask);
        seekPreviewFrameTask = null;
        seeking = false;
        closeSeekPreviewFrameExtractor();
        seekPreviewFramesUnavailable = false;
        lastSeekFrameRequestElapsedMs = 0L;
        clearSeekPreviewBitmap();
        if (seekPreviewBlock != null) seekPreviewBlock.setVisibility(View.GONE);
    }

    private void closeSeekPreviewFrameExtractor() {
        if (seekPreviewFrameFuture != null) seekPreviewFrameFuture.cancel(false);
        seekPreviewFrameFuture = null;
        seekPreviewGeneration++;
        FrameExtractor extractor = seekPreviewFrameExtractor;
        seekPreviewFrameExtractor = null;
        if (extractor != null) {
            try { extractor.close(); } catch (RuntimeException ignored) { }
        }
        seekPreviewSourceKey = "";
    }

    private void replaceSeekPreviewBitmap(Bitmap bitmap) {
        if (seekPreviewFrameView == null || bitmap == null) {
            recycleBitmap(bitmap);
            return;
        }
        Bitmap previous = seekPreviewBitmap;
        seekPreviewBitmap = bitmap;
        seekPreviewFrameView.setImageBitmap(bitmap);
        seekPreviewBlock.setFrameAvailable(true);
        if (previous != bitmap) recycleBitmap(previous);
    }

    private void clearSeekPreviewBitmap() {
        if (seekPreviewFrameView != null) {
            seekPreviewFrameView.setImageDrawable(null);
            seekPreviewBlock.setFrameAvailable(false);
        }
        Bitmap previous = seekPreviewBitmap;
        seekPreviewBitmap = null;
        recycleBitmap(previous);
    }

    private static void recycleBitmap(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    private void seekBy(long amountMs) {
        if (player == null) return;
        long duration = player.getDuration();
        long next = Math.max(0L, player.getCurrentPosition() + amountMs);
        if (duration > 0L) next = Math.min(next, duration);
        player.seekTo(next);
        saveProgress();
        sendObserverProgress();
        updateTimeAndPrompts();
        scheduleTimelineRefresh();
        if (!isActuallyInPictureInPicture()) setControlsVisible(true);
    }

    private void replay() {
        if (player == null) return;
        if (television && queuedEpisodeResolution != null
                && !queuedEpisodeResolution.playbackStarted) {
            // Restart is the user's explicit choice to cancel this lookup. Keep focus on
            // Restart instead of restoring it to Next as the cancellation re-enables Next.
            restoreNextEpisodeFocus = false;
            restoreRestartFocus = false;
            cancelQueuedEpisodeResolution();
        }
        currentEpisodeCompletionRecorded = false;
        continuationCompletionPersisted = false;
        queuedEpisodeNaturalEndPending = false;
        player.seekTo(0L);
        player.play();
        activePromptId = "";
        saveProgress();
        sendObserverProgress();
        setControlsVisible(true);
    }

    private String sourceButtonLabel() {
        String label = getString(R.string.player_sources_count, request.sources.size());
        return television ? label : String.valueOf(request.sources.size());
    }

    private Button createSourcesButton() {
        Button sourceButton = button(sourceButtonLabel(), v -> openSourcesDialog());
        stylePlayerActionButton(sourceButton);
        if (!television) {
            PhonePlayerChrome.styleAction(sourceButton,false,6);
            PhonePlayerChrome.actionIcon(sourceButton, "sources", Color.WHITE);
            updatePhoneSourcesDescription(sourceButton);
        }
        sourcesButton = sourceButton;
        return sourceButton;
    }

    private void updatePhoneSourcesDescription(Button button) {
        String label = "Sources · " + request.sources.size();
        button.setContentDescription(label);
        androidx.appcompat.widget.TooltipCompat.setTooltipText(button, label);
    }

    private Button createCaptionsButton() {
        captionsButton = button("", v -> toggleSubtitles());
        stylePlayerActionButton(captionsButton);
        if (!television) PhonePlayerChrome.styleAction(captionsButton,false,14);
        updateCaptionsButton();
        return captionsButton;
    }

    private void updateCaptionsButton() {
        if (captionsButton == null) return;
        captionsButton.setText(television ? (subtitlesEnabled ? "CC On" : "CC Off")
                : "");
        if (!television) PhonePlayerChrome.actionIcon(captionsButton, "captions", subtitlesEnabled ? TEAL : Color.WHITE);
        captionsButton.setContentDescription(subtitlesEnabled ? "Captions on" : "Captions off");
        if (!television) androidx.appcompat.widget.TooltipCompat.setTooltipText(captionsButton, subtitlesEnabled ? "Captions on" : "Captions off");
        captionsButton.setSelected(subtitlesEnabled);
        captionsButton.setTextColor(subtitlesEnabled ? TEAL : TEXT);
    }

    private Button createTracksButton() {
        Button tracksButton = button(television ? "♫  Tracks" : "", v -> openAudioTracksDialog());
        stylePlayerActionButton(tracksButton);
        if (!television) {
            PhonePlayerChrome.styleAction(tracksButton,false,14);
            PhonePlayerChrome.actionIcon(tracksButton, "tracks", Color.WHITE);
            tracksButton.setContentDescription("Tracks");
            androidx.appcompat.widget.TooltipCompat.setTooltipText(tracksButton, "Audio tracks");
        }
        return tracksButton;
    }

    private View createPhoneSubtitleDelayControls() {
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setBackground(PhonePlayerChrome.actionBackground(this, false));
        controls.setPadding(0,0,0,0);
        controls.setTag("player_phone_subtitle_delay");

        phoneSubtitleDelayDecreaseButton = button("−", v -> {
            adjustSubtitleDelay(-250L);
            setControlsVisible(true);
        });
        phoneSubtitleDelayDecreaseButton.setTag("player_phone_subtitle_delay_decrease");
        phoneSubtitleDelayDecreaseButton.setContentDescription(
                "Move subtitles earlier by 0.25 seconds");
        androidx.appcompat.widget.TooltipCompat.setTooltipText(phoneSubtitleDelayDecreaseButton, "Subtitles earlier");
        stylePlayerIconButton(phoneSubtitleDelayDecreaseButton);
        controls.addView(phoneSubtitleDelayDecreaseButton,
                new LinearLayout.LayoutParams(dp(48), dp(48)));

        phoneSubtitleDelayValue = text(phoneSubtitleDelayValueLabel(), 11, TEXT, true);
        phoneSubtitleDelayValue.setGravity(Gravity.CENTER);
        phoneSubtitleDelayValue.setTag("player_phone_subtitle_delay_value");
        phoneSubtitleDelayValue.setContentDescription(phoneSubtitleDelayDescription());
        int valueWidth = Math.max(dp(48), (int)Math.ceil(Math.max(
                phoneSubtitleDelayValue.getPaint().measureText("+10.00s"),
                phoneSubtitleDelayValue.getPaint().measureText("−10.00s"))) + dp(12));
        controls.addView(phoneSubtitleDelayValue,
                new LinearLayout.LayoutParams(valueWidth, dp(48)));

        phoneSubtitleDelayIncreaseButton = button("+", v -> {
            adjustSubtitleDelay(250L);
            setControlsVisible(true);
        });
        phoneSubtitleDelayIncreaseButton.setTag("player_phone_subtitle_delay_increase");
        phoneSubtitleDelayIncreaseButton.setContentDescription(
                "Move subtitles later by 0.25 seconds");
        androidx.appcompat.widget.TooltipCompat.setTooltipText(phoneSubtitleDelayIncreaseButton, "Subtitles later");
        stylePlayerIconButton(phoneSubtitleDelayIncreaseButton);
        controls.addView(phoneSubtitleDelayIncreaseButton,
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        return controls;
    }

    private void stylePlayerIconButton(Button button) {
        int size = television ? 32 : 48;
        button.setMinWidth(dp(size));
        button.setMinHeight(dp(size));
        if (!television) button.setTextSize(18);
        button.setPadding(dp(2), dp(2), dp(2), dp(2));
        PhonePlayerChrome.styleAction(button, true, 0);
    }

    private void stylePhonePictureInPictureButton(Button button) {
        PhonePlayerChrome.styleAction(button, false, 14);
    }

    private FrameLayout playerNavigationButton(String description, View.OnClickListener action) {
        return PlayerNavigationStyle.create(this, television, description, action);
    }

    private FrameLayout createNextEpisodeNavigationButton() {
        FrameLayout button = playerNavigationButton(
                "Play next episode", v -> advanceToNextEpisodeFromControl());
        Drawable icon = AppCompatResources.getDrawable(this,
                R.drawable.orbit_player_next_episode);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(Color.WHITE);
            button.addView(playerNavigationGlyph(icon, dp(PlayerNavigationStyle.ICON_DP), dp(PlayerNavigationStyle.ICON_DP)));
        }
        return button;
    }

    private FrameLayout createEpisodeCatalogueNavigationButton() {
        FrameLayout button = playerNavigationButton(
                "Browse episodes", v -> openEpisodeDrawer());
        Drawable icon = AppCompatResources.getDrawable(this,
                R.drawable.orbit_player_episode_list);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(Color.WHITE);
            button.addView(playerNavigationGlyph(icon, dp(PlayerNavigationStyle.ICON_DP), dp(PlayerNavigationStyle.ICON_DP)));
        }
        return button;
    }

    private void updateEpisodeCatalogueButton() {
        if (episodeCatalogueButton == null) return;
        boolean available = television && request != null
                && !request.episodeCatalogue.isEmpty();
        episodeCatalogueButton.setVisibility(available ? View.VISIBLE : View.GONE);
        episodeCatalogueButton.setEnabled(available);
        episodeCatalogueButton.setFocusable(available);
    }



    private void openEpisodeDrawer() {
        if (!television || request == null || request.episodeCatalogue.isEmpty()
                || root == null || episodeDrawerPanel != null || hasOpenDialog()) return;
        episodeDrawerPlayWhenReady = player != null && player.getPlayWhenReady();
        main.removeCallbacks(hideControlsTask);
        View backdrop = new View(this);
        backdrop.setBackgroundColor(0x9905080A);
        backdrop.setOnClickListener(view -> closeEpisodeDrawer());
        episodeDrawerBackdrop = backdrop;
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(18), dp(14), dp(18));
        panel.setBackgroundColor(0xFF10191B);
        GradientDrawable panelBorder = new GradientDrawable();
        panelBorder.setColor(0xFF10191B);
        panelBorder.setStroke(dp(1), 0x884DCDB8);
        panel.setBackground(panelBorder);
        panel.setElevation(dp(12));
        episodeDrawerPanel = panel;

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text("Episodes", 23, TEXT, true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));
        Button close = button("×", view -> closeEpisodeDrawer());
        close.setContentDescription("Close episode list");
        close.setTextSize(24);
        close.setMinWidth(dp(48));
        close.setMinHeight(dp(48));
        header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        Set<Integer> seasons = episodeDrawerSeasons();
        episodeDrawerSeason = initialEpisodeDrawerSeason(seasons);
        episodeDrawerTmdbArtwork.clear();
        episodeDrawerTmdbArtworkCheckedSeasons.clear();
        final PlaybackRequest drawerRequest = request;
        final int drawerGeneration = ++episodeArtworkGeneration;
        episodeDrawerSeasonChoices = new LinearLayout(this);
        episodeDrawerSeasonChoices.setGravity(Gravity.CENTER_VERTICAL);
        episodeDrawerSeasonChoices.setOrientation(LinearLayout.HORIZONTAL);
        final android.widget.HorizontalScrollView seasonScroll =
                new android.widget.HorizontalScrollView(this);
        if (seasons.size() > 1) {
            int visibleSeasonTabs = Math.min(4, seasons.size());
            int seasonTabWidth = Math.max(dp(1),
                    (episodeDrawerWidthPx() - dp(32)) / visibleSeasonTabs);
            for (Integer season : seasons) {
                final int seasonNumber = season;
                Button choice = button(episodeDrawerSeasonLabel(seasonNumber), view -> {
                    int generation = ++episodeArtworkGeneration;
                    cancelEpisodeDrawerThumbnailLoads();
                    episodeDrawerSeason = seasonNumber;
                    updateEpisodeDrawerSeasonFocus();
                    if (episodeDrawerAdapter != null) episodeDrawerAdapter.refresh();
                    focusEpisodeDrawerRowForCurrentEpisode();
                    loadEpisodeDrawerTmdbArtwork(drawerRequest, generation, seasonNumber);
                });
                choice.setId(View.generateViewId());
                choice.setTag(seasonNumber);
                choice.setTextSize(12);
                choice.setMinHeight(dp(42));
                choice.setMinWidth(0);
                choice.setMinimumWidth(0);
                choice.setPadding(dp(2), 0, dp(2), 0);
                LinearLayout.LayoutParams choiceParams =
                        new LinearLayout.LayoutParams(
                                Math.max(dp(1), seasonTabWidth - dp(4)), dp(42));
                choiceParams.leftMargin = dp(2);
                choiceParams.rightMargin = dp(2);
                episodeDrawerSeasonChoices.addView(choice, choiceParams);
                choice.setOnFocusChangeListener((view, focused) -> {
                    boolean selected = view.getTag() instanceof Integer
                            && ((Integer) view.getTag()) == episodeDrawerSeason;
                    view.setBackground(roundRect(focused ? SURFACE_HI
                            : selected ? 0xFF203B3A : SURFACE, dp(6)));
                    choice.setTextColor(focused || selected ? TEAL : TEXT);
                    if (focused) scrollEpisodeSeasonTabIntoView(seasonScroll, view);
                });
            }
            View endInset = new View(this);
            endInset.setFocusable(false);
            episodeDrawerSeasonChoices.addView(endInset,
                    new LinearLayout.LayoutParams(dp(4), dp(1)));
            updateEpisodeDrawerSeasonFocus();
            seasonScroll.setHorizontalScrollBarEnabled(false);
            seasonScroll.setFillViewport(true);
            seasonScroll.addView(episodeDrawerSeasonChoices,
                    new ViewGroup.LayoutParams(-2, -2));
            LinearLayout.LayoutParams seasonParams =
                    new LinearLayout.LayoutParams(-1, -2);
            seasonParams.topMargin = dp(10);
            seasonParams.bottomMargin = dp(10);
            panel.addView(seasonScroll, seasonParams);
            close.setNextFocusDownId(selectedEpisodeDrawerSeasonChoiceId());
        } else {
            episodeDrawerSeasonChoices = null;
        }

        RecyclerView rows = new RecyclerView(this);
        rows.setId(View.generateViewId());
        rows.setLayoutManager(new LinearLayoutManager(this, RecyclerView.VERTICAL, false));
        rows.setItemAnimator(null);
        rows.setClipChildren(false);
        rows.setClipToPadding(false);
        rows.setFocusable(true);
        rows.setFocusableInTouchMode(true);
        episodeDrawerRows = rows;
        episodeDrawerAdapter = new EpisodeDrawerAdapter();
        rows.setAdapter(episodeDrawerAdapter);
        if (seasons.size() > 1) {
            for (int index = 0; index < episodeDrawerSeasonChoices.getChildCount(); index++) {
                episodeDrawerSeasonChoices.getChildAt(index).setNextFocusDownId(rows.getId());
            }
            rows.setNextFocusUpId(selectedEpisodeDrawerSeasonChoiceId());
        } else {
            close.setNextFocusDownId(rows.getId());
        }
        LinearLayout.LayoutParams rowsParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        rowsParams.topMargin = dp(seasons.size() > 1 ? 0 : 14);
        panel.addView(rows, rowsParams);

        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                episodeDrawerWidthPx(), -1, Gravity.END | Gravity.TOP);
        root.addView(panel, panelParams);
        if (seasons.size() > 1) {
            View initialSeasonChoice = findViewById(selectedEpisodeDrawerSeasonChoiceId());
            if (initialSeasonChoice != null) {
                seasonScroll.post(() -> scrollEpisodeSeasonTabIntoView(
                        seasonScroll, initialSeasonChoice));
            }
        }
        if (player != null && episodeDrawerPlayWhenReady) player.pause();
        focusEpisodeDrawerRowForCurrentEpisode();
        loadEpisodeDrawerTmdbArtwork(drawerRequest, drawerGeneration, episodeDrawerSeason);
    }

    private int episodeDrawerWidthPx() {
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        return Math.min(screenWidth, dp(200));
    }

    private void scrollEpisodeSeasonTabIntoView(
            android.widget.HorizontalScrollView scroll, View tab) {
        if (scroll == null || tab == null) return;
        scroll.post(() -> {
            int scrollX = scroll.getScrollX();
            if (tab.getLeft() < scrollX) {
                scroll.smoothScrollTo(tab.getLeft(), 0);
            } else if (tab.getRight() > scrollX + scroll.getWidth()) {
                scroll.smoothScrollTo(tab.getLeft(), 0);
            }
        });
    }

    private void loadEpisodeDrawerTmdbArtwork(PlaybackRequest expectedRequest,
            int generation, int season) {
        if (!isCurrentEpisodeDrawerArtworkContext(expectedRequest, generation, season)
                || !(getApplication() instanceof OrbitApplication)
                || expectedRequest.media.providerId.isEmpty()
                || expectedRequest.media.stableId.isEmpty()) return;
        final String profileId = expectedRequest.profileId;
        final String providerId = expectedRequest.media.providerId;
        final com.auras.orbit.providers.MediaItem seed;
        try {
            String title = expectedRequest.media.title.isEmpty()
                    ? "Series" : expectedRequest.media.title;
            seed = new com.auras.orbit.providers.MediaItem(expectedRequest.media.stableId,
                    title, com.auras.orbit.providers.MediaKind.SERIES,
                    expectedRequest.media.detailUrl, "", "", "");
        } catch (RuntimeException invalidIdentity) {
            return;
        }
        OrbitApplication application = (OrbitApplication) getApplication();
        application.readSafeMetadataDisplay(profileId, providerId, seed, snapshot -> {
            if (!isCurrentEpisodeDrawerArtworkContext(expectedRequest, generation, season)
                    || snapshot == null || !snapshot.tmdbDecisionReadSucceeded) return;
            final com.auras.orbit.metadata.store.OrbitMetadataUserDecisions.TmdbLink link =
                    snapshot.tmdbLink;
            if (link == null || link.rejected || link.id <= 0
                    || !"SERIES".equals(link.kind)) return;
            application.readCachedProviderTmdbEpisodeArtwork(profileId, providerId, seed,
                    link, cached -> {
                        if (!isCurrentEpisodeDrawerArtworkContext(expectedRequest,
                                generation, season)) return;
                        mergeEpisodeDrawerTmdbArtwork(cached, null);
                        if (episodeDrawerAdapter != null) episodeDrawerAdapter.refresh();
                        refreshMissingEpisodeDrawerTmdbArtwork(application, expectedRequest,
                                generation, season, profileId, providerId, seed, link);
                    });
        });
    }

    private void refreshMissingEpisodeDrawerTmdbArtwork(OrbitApplication application,
            PlaybackRequest expectedRequest, int generation, int season, String profileId,
            String providerId, com.auras.orbit.providers.MediaItem seed,
            com.auras.orbit.metadata.store.OrbitMetadataUserDecisions.TmdbLink link) {
        if (!isCurrentEpisodeDrawerArtworkContext(expectedRequest, generation, season)
                || episodeDrawerTmdbArtworkCheckedSeasons.contains(season)) return;
        HashSet<Long> missingPositions = new HashSet<>();
        for (PlaybackRequest.EpisodeCatalogueItem item : visibleEpisodeDrawerItems()) {
            PlaybackRequest.EpisodeMetadata episode = item.episode;
            if (episode == null || episode.season != season || episode.number < 1
                    || episode.season < 0 || episode.season > 999) continue;
            long position = com.auras.orbit.metadata.TmdbEpisodeArtworkRepository
                    .positionKey(episode.season, episode.number);
            String cachedStill = episodeDrawerTmdbArtwork.get(position);
            boolean hasTmdbStill = PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(cachedStill)
                    || PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(episode.tmdbStillUrl);
            boolean hasProviderArt = PlaybackRequest.isSafeProviderEpisodeArtworkUrl(
                    episode.providerArtworkUrl);
            boolean hasRetainedEpisodeArt = hasRetainedEpisodeArtwork(
                    episodeArtworkReference(episode));
            if (!hasTmdbStill && !hasProviderArt && !hasRetainedEpisodeArt) {
                missingPositions.add(position);
            }
        }
        if (missingPositions.isEmpty()) return;
        // The persistent cache is title-scoped, not season-scoped. Track negative results per
        // selected season for this drawer session, and only make one bounded season request.
        episodeDrawerTmdbArtworkCheckedSeasons.add(season);
        application.refreshProviderTmdbEpisodeArtwork(profileId, providerId, seed, link,
                missingPositions, artwork -> {
                    if (!isCurrentEpisodeDrawerArtworkContext(expectedRequest,
                            generation, season)) return;
                    mergeEpisodeDrawerTmdbArtwork(artwork, season);
                    if (episodeDrawerAdapter != null) episodeDrawerAdapter.refresh();
                });
    }

    private void mergeEpisodeDrawerTmdbArtwork(Map<Long, String> artwork, Integer onlySeason) {
        if (artwork == null || artwork.isEmpty()) return;
        for (Map.Entry<Long, String> entry : artwork.entrySet()) {
            Long position = entry.getKey();
            String url = entry.getValue();
            if (position == null || !PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(url)) continue;
            int season = (int) (position >>> 32);
            if (onlySeason != null && season != onlySeason) continue;
            episodeDrawerTmdbArtwork.put(position, url);
        }
    }

    private boolean isCurrentEpisodeDrawerArtworkContext(PlaybackRequest expectedRequest,
            int generation, int season) {
        return expectedRequest != null && request == expectedRequest
                && episodeDrawerPanel != null && episodeDrawerSeason == season
                && generation == episodeArtworkGeneration && !isFinishing() && !isDestroyed()
                && TextUtils.equals(request.profileId, expectedRequest.profileId)
                && TextUtils.equals(request.media.providerId, expectedRequest.media.providerId)
                && TextUtils.equals(request.media.stableId, expectedRequest.media.stableId)
                && TextUtils.equals(request.media.detailUrl, expectedRequest.media.detailUrl);
    }

    private Set<Integer> episodeDrawerSeasons() {
        LinkedHashSet<Integer> seasons = new LinkedHashSet<>();
        if (request != null) {
            for (PlaybackRequest.EpisodeCatalogueItem item : request.episodeCatalogue) {
                seasons.add(item.episode.season);
            }
        }
        return seasons;
    }

    private int initialEpisodeDrawerSeason(Set<Integer> seasons) {
        if (request != null) {
            for (Integer season : seasons) {
                if (season == request.episode.season) return season;
            }
        }
        return seasons.isEmpty() ? Integer.MIN_VALUE : seasons.iterator().next();
    }

    private String episodeDrawerSeasonLabel(int season) {
        if (season < 1) return "S00";
        return season < 10 ? "S0" + season : "S" + season;
    }

    private void updateEpisodeDrawerSeasonFocus() {
        if (episodeDrawerSeasonChoices == null) return;
        for (int index = 0; index < episodeDrawerSeasonChoices.getChildCount(); index++) {
            View child = episodeDrawerSeasonChoices.getChildAt(index);
            if (!(child instanceof Button)) continue;
            Button choice = (Button) child;
            boolean selected = child.getTag() instanceof Integer
                    && ((Integer) child.getTag()) == episodeDrawerSeason;
            child.setSelected(selected);
            choice.setTextColor(selected ? TEAL : TEXT);
            GradientDrawable background = new GradientDrawable();
            background.setColor(selected ? 0xFF203B3A : 0xFF1A2426);
            background.setCornerRadius(dp(6));
            background.setStroke(dp(selected ? 2 : 1),
                    selected ? TEAL : 0x553E5557);
            child.setBackground(background);
        }
    }

    private int selectedEpisodeDrawerSeasonChoiceId() {
        if (episodeDrawerSeasonChoices == null) return View.NO_ID;
        for (int index = 0; index < episodeDrawerSeasonChoices.getChildCount(); index++) {
            View child = episodeDrawerSeasonChoices.getChildAt(index);
            if (child.getTag() instanceof Integer
                    && ((Integer) child.getTag()) == episodeDrawerSeason) {
                return child.getId();
            }
        }
        return episodeDrawerSeasonChoices.getChildCount() == 0
                ? View.NO_ID : episodeDrawerSeasonChoices.getChildAt(0).getId();
    }

    private List<PlaybackRequest.EpisodeCatalogueItem> visibleEpisodeDrawerItems() {
        ArrayList<PlaybackRequest.EpisodeCatalogueItem> visible = new ArrayList<>();
        if (request == null) return visible;
        for (PlaybackRequest.EpisodeCatalogueItem item : request.episodeCatalogue) {
            if (item.episode.season == episodeDrawerSeason) visible.add(item);
        }
        return visible;
    }

    private void focusEpisodeDrawerRowForCurrentEpisode() {
        RecyclerView rows = episodeDrawerRows;
        if (rows == null || episodeDrawerAdapter == null) {
            focusSelectedEpisodeDrawerSeason();
            return;
        }
        int index = episodeDrawerAdapter.indexForCurrentEpisode();
        if (index < 0) index = episodeDrawerAdapter.firstPlayableIndex();
        if (index < 0 && episodeDrawerAdapter.getItemCount() > 0) index = 0;
        if (index < 0) {
            focusSelectedEpisodeDrawerSeason();
            return;
        }
        final int focusIndex = index;
        rows.scrollToPosition(focusIndex);
        rows.post(() -> {
            RecyclerView.ViewHolder holder = rows.findViewHolderForAdapterPosition(focusIndex);
            if (holder != null && holder.itemView.isFocusable()) {
                holder.itemView.requestFocus();
            } else {
                focusSelectedEpisodeDrawerSeason();
            }
        });
    }

    private void focusSelectedEpisodeDrawerSeason() {
        LinearLayout choices = episodeDrawerSeasonChoices;
        if (choices == null) return;
        int selectedId = selectedEpisodeDrawerSeasonChoiceId();
        if (selectedId == View.NO_ID) return;
        View selected = choices.findViewById(selectedId);
        if (selected != null && selected.isShown() && selected.isFocusable()) {
            selected.requestFocus();
        }
    }

    private void selectEpisodeFromDrawer(PlaybackRequest.EpisodeCatalogueItem entry) {
        if (entry == null || !entry.isPlayable() || request == null) return;
        PlaybackRequest.QueueItem selected;
        try {
            selected = new PlaybackRequest.QueueItem("episode-selection-" + UUID.randomUUID(),
                    request.media.providerId, entry.providerData, request.media, entry.episode,
                    Collections.emptyList(), entry.alternativeOnly);
        } catch (RuntimeException malformedEpisode) {
            return;
        }
        if (!request.containsEpisodeCatalogueItem(selected)) return;
        boolean alreadyCurrent = request.episode.id.equals(entry.episode.id);
        boolean playWhenReady = episodeDrawerPlayWhenReady;
        closeEpisodeDrawer(alreadyCurrent);
        // An explicit catalogue choice supersedes any earlier Next or catalogue lookup.
        // Closing the batch and advancing its generation makes any late callback stale.
        if (queuedEpisodeResolution != null) cancelQueuedEpisodeResolution();
        if (alreadyCurrent) return;
        beginEpisodeAdvance(selected, false, false, true, playWhenReady);
    }

    private void closeEpisodeDrawer() {
        closeEpisodeDrawer(true);
    }

    private void closeEpisodeDrawer(boolean resumeIfPlaying) {
        if (episodeDrawerPanel == null) return;
        boolean resume = resumeIfPlaying && episodeDrawerPlayWhenReady;
        episodeDrawerPlayWhenReady = false;
        episodeArtworkGeneration++;
        cancelEpisodeDrawerThumbnailLoads();
        if (root != null) {
            root.removeView(episodeDrawerPanel);
            if (episodeDrawerBackdrop != null) root.removeView(episodeDrawerBackdrop);
        }
        episodeDrawerPanel = null;
        episodeDrawerBackdrop = null;
        episodeDrawerRows = null;
        episodeDrawerAdapter = null;
        episodeDrawerSeasonChoices = null;
        episodeDrawerTmdbArtwork.clear();
        episodeDrawerTmdbArtworkCheckedSeasons.clear();
        if (episodeCatalogueButton != null && episodeCatalogueButton.isShown()) {
            episodeCatalogueButton.requestFocus();
        }
        if (resume && player != null && activityResumed) player.play();
        if (controlsVisible) scheduleControlsHide();
    }

    private void restorePlayerAfterEpisodeSelectionFailure(boolean resume) {
        if (resume && player != null && activityResumed && !player.isPlaying()) player.play();
    }

    private Drawable episodeDrawerCardBackground(boolean selected) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(selected ? 0xFF172622 : Color.TRANSPARENT);
        background.setCornerRadius(dp(7));
        return background;
    }

    private String episodeArtworkReference(PlaybackRequest.EpisodeMetadata episode) {
        if (episode != null && PlaybackRequest.isSafeLibraryArtworkReference(episode.artworkRef)) {
            return episode.artworkRef;
        }
        return "";
    }

    private void retainCurrentEpisodeArtwork(PlaybackRequest expectedRequest,
            PlaybackRequest.EpisodeMetadata episode, ArtworkRepository.Candidate candidate,
            byte[] imageBytes) {
        if (expectedRequest == null || episode == null || candidate == null
                || request != expectedRequest || libraryStore == null
                || !sameEpisode(expectedRequest.episode, episode)) return;
        String profileId = expectedRequest.profileId;
        String stableId = expectedRequest.media.stableId;
        Set<String> pinned = retainedArtworkPins(profileId);
        String retainedReference = ArtworkRepository.retainDownloadedBytes(
                getApplicationContext(), profileId, candidate, imageBytes, pinned);
        if (TextUtils.isEmpty(retainedReference) || request != expectedRequest) return;
        RetainedEpisodeArtwork retained = new RetainedEpisodeArtwork(profileId, stableId,
                episode, retainedReference);
        retainedResumeEpisodeArtwork = retained;
        applyRetainedEpisodeArtworkIfCurrent(expectedRequest, retained);
    }

    private Set<String> retainedArtworkPins(String profileId) {
        LinkedHashSet<String> pinned = new LinkedHashSet<>();
        LocalLibraryStore store = libraryStore;
        if (store == null || TextUtils.isEmpty(profileId)) return pinned;
        for (SavedTitle title : store.getSavedTitles(profileId)) {
            addArtworkPin(pinned, profileId, title.posterUrl);
            addArtworkPin(pinned, profileId, title.resumeArtworkRef);
        }
        for (SavedTitle progress : store.getContinueWatching(profileId, Integer.MAX_VALUE)) {
            addArtworkPin(pinned, profileId, progress.posterUrl);
            addArtworkPin(pinned, profileId, progress.resumeArtworkRef);
        }
        return pinned;
    }

    private void addArtworkPin(Set<String> pinned, String profileId, String reference) {
        if (pinned != null && ArtworkRepository.isLibraryReferenceForProfile(profileId, reference)) {
            pinned.add(reference);
        }
    }

    private void applyRetainedEpisodeArtworkIfCurrent(PlaybackRequest expectedRequest,
            RetainedEpisodeArtwork retained) {
        if (expectedRequest == null || retained == null || request != expectedRequest
                || libraryStore == null
                || !TextUtils.equals(expectedRequest.profileId, retained.profileId)
                || !TextUtils.equals(expectedRequest.media.stableId, retained.stableId)
                || !sameEpisode(expectedRequest.episode, retained.episode)
                || !ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                        retained.reference)) return;
        SavedTitle current = libraryStore.getPlaybackProgress(retained.profileId,
                retained.stableId);
        if (current == null
                || !TextUtils.equals(current.sourceId, expectedRequest.media.providerId)
                || !progressMatchesEpisode(current, retained.episode)) return;
        if (TextUtils.equals(current.resumeArtworkRef, retained.reference)
                || !TextUtils.equals(retained.reference, preferredResumeArtwork(
                        expectedRequest, current.resumeArtworkRef, retained.reference))) return;
        libraryStore.compareAndSetResumeArtworkRef(retained.profileId, retained.stableId,
                expectedRequest.media.providerId, current.updatedAt,
                current.resumeEpisodeId, current.resumeEpisodeTitle,
                current.resumeSeason, current.resumeEpisodeNumber, current.resumeArtworkRef,
                retained.reference);
    }

    /** Keep valid exact artwork rather than replacing it with a title-level fallback. */
    private String preferredResumeArtwork(PlaybackRequest playback, String existing, String proposed) {
        if (TextUtils.isEmpty(existing)
                || !ArtworkRepository.isLibraryReferenceForProfile(playback.profileId, existing)
                || !ArtworkRepository.isRetainedFileAvailable(getApplicationContext(), existing)) {
            return proposed;
        }
        if (TextUtils.isEmpty(proposed) || TextUtils.equals(existing, proposed)) return existing;
        if (!"SERIES".equalsIgnoreCase(playback.media.mediaType)) return existing;
        ArtworkRepository.Candidate tmdb = episodeArtworkCandidate(playback, playback.episode,
                ArtworkRepository.Role.EPISODE_STILL, playback.episode.tmdbStillUrl, true);
        if (tmdb != null && TextUtils.equals(proposed,
                ArtworkRepository.libraryReference(playback.profileId, tmdb))) return proposed;
        ArtworkRepository.Candidate fallback = episodeArtworkCandidate(playback, playback.episode,
                ArtworkRepository.Role.POSTER, playback.media.providerFallbackArtworkUrl, false);
        boolean existingIsTitleArt = TextUtils.equals(existing, playback.media.resumeArtworkRef)
                || TextUtils.equals(existing, playback.media.posterUri)
                || fallback != null && TextUtils.equals(existing,
                        ArtworkRepository.libraryReference(playback.profileId, fallback));
        boolean proposedIsTitleArt = TextUtils.equals(proposed, playback.media.resumeArtworkRef)
                || TextUtils.equals(proposed, playback.media.posterUri)
                || fallback != null && TextUtils.equals(proposed,
                        ArtworkRepository.libraryReference(playback.profileId, fallback));
        return existingIsTitleArt && !proposedIsTitleArt ? proposed : existing;
    }

    private boolean progressMatchesEpisode(SavedTitle progress,
            PlaybackRequest.EpisodeMetadata episode) {
        return progress != null && episode != null
                && TextUtils.equals(progress.resumeEpisodeId, episode.id)
                && TextUtils.equals(progress.resumeEpisodeTitle, episode.title)
                && progress.resumeSeason == episode.season
                && progress.resumeEpisodeNumber == episode.number;
    }

    private static boolean sameEpisode(PlaybackRequest.EpisodeMetadata left,
            PlaybackRequest.EpisodeMetadata right) {
        return left != null && right != null
                && TextUtils.equals(left.id, right.id)
                && TextUtils.equals(left.title, right.title)
                && left.season == right.season && left.number == right.number;
    }

    private boolean isPendingEpisodeArtworkFor(PlaybackRequest currentRequest) {
        RetainedEpisodeArtwork retained = retainedResumeEpisodeArtwork;
        return retained != null && currentRequest != null
                && TextUtils.equals(retained.profileId, currentRequest.profileId)
                && TextUtils.equals(retained.stableId, currentRequest.media.stableId)
                && sameEpisode(retained.episode, currentRequest.episode)
                && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                        retained.reference);
    }

    /** Retain movie artwork independently of the player lifecycle, but never replace newer art. */
    private void queueMovieResumeArtworkFetch(PlaybackRequest expectedRequest) {
        if (expectedRequest == null || expectedRequest.ephemeral || libraryStore == null) return;
        queueMissingContinuationArtwork(expectedRequest, expectedRequest.episode);
    }

    private void queueMissingContinuationArtwork(PlaybackRequest expectedRequest,
            PlaybackRequest.EpisodeMetadata episode) {
        if (expectedRequest == null || expectedRequest.ephemeral || libraryStore == null || episode == null) return;
        String profileId = expectedRequest.profileId;
        String stableId = expectedRequest.media.stableId;
        String providerId = expectedRequest.media.providerId;
        ArrayList<ArtworkRepository.Candidate> candidates = new ArrayList<>();
        if ("SERIES".equalsIgnoreCase(expectedRequest.media.mediaType)) {
            ArtworkRepository.Candidate tmdb = episodeArtworkCandidate(expectedRequest, episode,
                    ArtworkRepository.Role.EPISODE_STILL, episode.tmdbStillUrl, true);
            ArtworkRepository.Candidate provider = episodeArtworkCandidate(expectedRequest, episode,
                    ArtworkRepository.Role.EPISODE_STILL, episode.providerArtworkUrl, false);
            if (tmdb != null) candidates.add(tmdb);
            if (provider != null) candidates.add(provider);
        }
        ArtworkRepository.Candidate fallback = episodeArtworkCandidate(expectedRequest,
                episode, ArtworkRepository.Role.POSTER,
                expectedRequest.media.providerFallbackArtworkUrl, false);
        if (fallback != null) candidates.add(fallback);
        if (candidates.isEmpty()) return;
        SavedTitle initial = libraryStore.getPlaybackProgress(profileId, stableId);
        if (initial == null || !TextUtils.equals(initial.sourceId, providerId)
                || !progressMatchesEpisode(initial, episode)
                || !TextUtils.isEmpty(initial.resumeArtworkRef)
                        && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                                initial.resumeArtworkRef)) return;
        String attempt = "continuation|" + episode.id + "|" + episodeArtworkAttemptKey(expectedRequest, candidates);
        if (!resumeEpisodeArtworkAttempts.add(attempt)) return;
        android.content.Context app = getApplicationContext();
        Set<String> pins = retainedArtworkPins(profileId);
        try {
            LOGO_EXECUTOR.submit(() -> {
                String retained = "";
                for (ArtworkRepository.Candidate candidate : candidates) {
                    retained = ArtworkRepository.libraryReference(profileId, candidate);
                    if (ArtworkRepository.isRetainedFileAvailable(app, retained)) break;
                    byte[] bytes = ArtworkRepository.fetch(candidate, MAX_EPISODE_STILL_LOAD_MS, null);
                    retained = bytes == null ? "" : ArtworkRepository.retainDownloadedBytes(
                            app, profileId, candidate, bytes, pins);
                    if (!TextUtils.isEmpty(retained)) break;
                }
                if (TextUtils.isEmpty(retained)) return;
                LocalLibraryStore store = new LocalLibraryStore(app);
                try {
                    SavedTitle current = store.getPlaybackProgress(profileId, stableId);
                    if (current == null || !TextUtils.equals(current.sourceId, providerId)
                            || !TextUtils.equals(current.mediaType, initial.mediaType)
                            || !progressMatchesEpisode(current, episode)
                            || LocalLibraryStore.CONTINUATION_CAUGHT_UP.equals(current.continuationState)
                            || !TextUtils.isEmpty(current.resumeArtworkRef)
                                && ArtworkRepository.isRetainedFileAvailable(app, current.resumeArtworkRef)) return;
                    store.compareAndSetResumeArtworkRef(profileId, stableId, providerId, current.updatedAt,
                            current.resumeEpisodeId, current.resumeEpisodeTitle, current.resumeSeason,
                            current.resumeEpisodeNumber, current.resumeArtworkRef, retained);
                } finally {
                    store.close();
                }
            });
        } catch (RuntimeException rejected) {
            resumeEpisodeArtworkAttempts.remove(attempt);
        }
    }

    private void queueResumeEpisodeArtworkFetch(PlaybackRequest expectedRequest) {
        if (expectedRequest == null || request != expectedRequest || expectedRequest.ephemeral
                || libraryStore == null || expectedRequest.episode == null
                || expectedRequest.episode.season < 0 || expectedRequest.episode.number < 1
                || !TextUtils.equals("SERIES", expectedRequest.media.mediaType.toUpperCase(Locale.ROOT))) {
            return;
        }
        PlaybackRequest.EpisodeMetadata episode = expectedRequest.episode;
        String profileId = expectedRequest.profileId;
        String stableId = expectedRequest.media.stableId;
        ArrayList<ArtworkRepository.Candidate> candidates = new ArrayList<>(3);
        ArtworkRepository.Candidate tmdb = episodeArtworkCandidate(expectedRequest,
                episode, ArtworkRepository.Role.EPISODE_STILL, episode.tmdbStillUrl, true);
        ArtworkRepository.Candidate provider = episodeArtworkCandidate(expectedRequest,
                episode, ArtworkRepository.Role.EPISODE_STILL, episode.providerArtworkUrl, false);
        if (tmdb != null) candidates.add(tmdb);
        if (provider != null) candidates.add(provider);
        if (!hasRetainedTitleArtworkForProfile(expectedRequest)) {
            ArtworkRepository.Candidate fallback = episodeArtworkCandidate(expectedRequest,
                    episode, ArtworkRepository.Role.POSTER,
                    expectedRequest.media.providerFallbackArtworkUrl,
                    false);
            if (fallback != null) candidates.add(fallback);
        }
        if (candidates.isEmpty()) return;

        RetainedEpisodeArtwork pendingArtwork = retainedResumeEpisodeArtwork;
        if (isPendingEpisodeArtworkFor(expectedRequest)
                && (tmdb == null || TextUtils.equals(pendingArtwork.reference,
                        ArtworkRepository.libraryReference(profileId, tmdb)))) return;

        boolean retainedFallbackAvailable = false;
        boolean retainedPreferredTmdb = false;
        for (ArtworkRepository.Candidate candidate : candidates) {
            String cached = ArtworkRepository.libraryReference(profileId, candidate);
            if (!TextUtils.isEmpty(cached)
                    && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(), cached)) {
                RetainedEpisodeArtwork retained = new RetainedEpisodeArtwork(profileId, stableId,
                        episode, cached);
                retainedResumeEpisodeArtwork = retained;
                applyRetainedEpisodeArtworkIfCurrent(expectedRequest, retained);
                retainedFallbackAvailable = true;
                retainedPreferredTmdb = candidate == tmdb;
                break;
            }
        }
        if (retainedFallbackAvailable && (tmdb == null || retainedPreferredTmdb)) return;

        String attemptKey = episodeArtworkAttemptKey(expectedRequest, candidates);
        if (!resumeEpisodeArtworkAttempts.add(attemptKey)) return;
        try {
            LOGO_EXECUTOR.submit(() -> {
                try {
                    for (ArtworkRepository.Candidate candidate : candidates) {
                        if (request != expectedRequest) return;
                        Bitmap bitmap = downloadEpisodeArtwork(candidate,
                                new EpisodeArtworkLoad(), expectedRequest, episode);
                        if (bitmap != null) {
                            if (isPendingEpisodeArtworkFor(expectedRequest)) {
                                EPISODE_STILL_CACHE.put(candidate.url(), bitmap);
                                return;
                            }
                            bitmap.recycle();
                        }
                    }
                } finally {
                    // A single bounded attempt is made per episode per player session.
                }
            });
        } catch (RuntimeException rejected) {
            resumeEpisodeArtworkAttempts.remove(attemptKey);
        }
    }

    private String episodeArtworkAttemptKey(PlaybackRequest expectedRequest,
            List<ArtworkRepository.Candidate> candidates) {
        StringBuilder key = new StringBuilder(expectedRequest.profileId).append('|')
                .append(expectedRequest.media.stableId).append('|')
                .append(expectedRequest.episode.id).append('|')
                .append(expectedRequest.episode.season).append('|')
                .append(expectedRequest.episode.number);
        for (ArtworkRepository.Candidate candidate : candidates) {
            key.append('|').append(candidate.url());
        }
        return key.toString();
    }

    private static final class RetainedEpisodeArtwork {
        final String profileId;
        final String stableId;
        final PlaybackRequest.EpisodeMetadata episode;
        final String reference;
        RetainedEpisodeArtwork(String profileId, String stableId,
                PlaybackRequest.EpisodeMetadata episode, String reference) {
            this.profileId = profileId;
            this.stableId = stableId;
            this.episode = episode;
            this.reference = reference;
        }
    }

    private static final class EpisodeArtworkLoad {
        private volatile boolean cancelled;
        private Future<?> future;
        private HttpURLConnection connection;

        synchronized void setFuture(Future<?> value) {
            if (cancelled) value.cancel(true);
            else future = value;
        }

        synchronized void attachConnection(HttpURLConnection value) {
            if (cancelled) value.disconnect();
            else connection = value;
        }

        synchronized void clearConnection(HttpURLConnection value) {
            if (connection == value) connection = null;
        }

        boolean isCancelled() { return cancelled || Thread.currentThread().isInterrupted(); }

        void cancel() {
            Future<?> pending;
            HttpURLConnection active;
            synchronized (this) {
                cancelled = true;
                pending = future;
                active = connection;
                future = null;
                connection = null;
            }
            if (pending != null) {
                pending.cancel(true);
                if (pending instanceof Runnable && LOGO_EXECUTOR instanceof ThreadPoolExecutor) {
                    ((ThreadPoolExecutor) LOGO_EXECUTOR).remove((Runnable) pending);
                }
            }
            if (active != null) active.disconnect();
        }
    }

    private void cancelEpisodeDrawerThumbnailLoad(ImageView image) {
        EpisodeArtworkLoad load;
        synchronized (episodeArtworkLoadsLock) {
            load = episodeArtworkLoads.remove(image);
        }
        if (load != null) load.cancel();
    }

    private void cancelEpisodeDrawerThumbnailLoads() {
        ArrayList<EpisodeArtworkLoad> loads;
        synchronized (episodeArtworkLoadsLock) {
            loads = new ArrayList<>(episodeArtworkLoads.values());
            episodeArtworkLoads.clear();
        }
        for (EpisodeArtworkLoad load : loads) load.cancel();
    }

    private void removeEpisodeDrawerThumbnailLoad(ImageView image, EpisodeArtworkLoad load) {
        synchronized (episodeArtworkLoadsLock) {
            if (episodeArtworkLoads.get(image) == load) episodeArtworkLoads.remove(image);
        }
    }

    private void loadEpisodeDrawerThumbnail(ImageView image, PlaybackRequest.EpisodeMetadata episode) {
        loadEpisodeDrawerThumbnail(image, episode, 0);
    }

    private void loadEpisodeDrawerThumbnail(ImageView image,
            PlaybackRequest.EpisodeMetadata episode, int retainedArtworkRetry) {
        cancelEpisodeDrawerThumbnailLoad(image);
        String selectedTmdbStillUrl = "";
        if (episode != null && episode.season >= 0 && episode.number >= 1) {
            long position = com.auras.orbit.metadata.TmdbEpisodeArtworkRepository
                    .positionKey(episode.season, episode.number);
            String cachedStill = episodeDrawerTmdbArtwork.get(position);
            if (PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(cachedStill)) {
                selectedTmdbStillUrl = cachedStill;
            }
        }
        if (TextUtils.isEmpty(selectedTmdbStillUrl) && episode != null
                && PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(episode.tmdbStillUrl)) {
            selectedTmdbStillUrl = episode.tmdbStillUrl;
        }
        final String tmdbStillUrl = selectedTmdbStillUrl;
        String providerArtworkUrl = episode != null
                && PlaybackRequest.isSafeProviderEpisodeArtworkUrl(episode.providerArtworkUrl)
                ? episode.providerArtworkUrl : "";
        final PlaybackRequest expectedRequest = request;
        final ArtworkRepository.Candidate tmdbCandidate = episodeArtworkCandidate(
                expectedRequest, episode, ArtworkRepository.Role.EPISODE_STILL,
                tmdbStillUrl, true);
        final ArtworkRepository.Candidate providerCandidate = episodeArtworkCandidate(
                expectedRequest, episode, ArtworkRepository.Role.EPISODE_STILL,
                providerArtworkUrl, false);
        String episodeReference = episodeArtworkReference(episode);
        String imageKey = (episode == null ? "" : episode.id) + "|" + tmdbStillUrl
                + "|" + providerArtworkUrl + "|" + episodeReference;
        image.setImageDrawable(null);
        image.setImageTintList(null);
        image.setBackgroundColor(0xFF172120);
        image.setTag(imageKey);
        if (TextUtils.isEmpty(tmdbStillUrl) && TextUtils.isEmpty(providerArtworkUrl)
                && TextUtils.isEmpty(episodeReference)) return;
        final int generation = episodeArtworkGeneration;
        final EpisodeArtworkLoad load = new EpisodeArtworkLoad();
        synchronized (episodeArtworkLoadsLock) {
            episodeArtworkLoads.put(image, load);
        }
        try {
            Future<?> future = LOGO_EXECUTOR.submit(() -> {
                try {
                    if (load.isCancelled()) return;
                    Bitmap bitmap = TextUtils.isEmpty(tmdbStillUrl)
                            ? null : EPISODE_STILL_CACHE.get(tmdbStillUrl);
                    if (bitmap == null && retainedArtworkRetry == 0
                            && tmdbCandidate != null) {
                        bitmap = downloadEpisodeArtwork(tmdbCandidate, load,
                                expectedRequest, episode);
                        if (bitmap != null && !load.isCancelled()) {
                            EPISODE_STILL_CACHE.put(tmdbStillUrl, bitmap);
                        }
                    }
                    if (bitmap == null && !load.isCancelled()) {
                        bitmap = loadRetainedEpisodeArtwork(episodeReference);
                    }
                    if (bitmap == null && !load.isCancelled()
                            && providerCandidate != null) {
                        bitmap = EPISODE_STILL_CACHE.get(providerArtworkUrl);
                        if (bitmap == null && !load.isCancelled()) {
                            bitmap = downloadEpisodeArtwork(providerCandidate, load,
                                    expectedRequest, episode);
                            if (bitmap != null && !load.isCancelled()) {
                                EPISODE_STILL_CACHE.put(providerArtworkUrl, bitmap);
                            }
                        }
                    }
                    if (bitmap == null || load.isCancelled()) {
                        if (!load.isCancelled()
                                && retainedArtworkRetry < MAX_EPISODE_ARTWORK_RETRIES
                                && !TextUtils.isEmpty(episodeReference)) {
                            int nextRetry = retainedArtworkRetry + 1;
                            main.postDelayed(() -> {
                                if (episodeDrawerPanel == null
                                        || generation != episodeArtworkGeneration
                                        || !image.isAttachedToWindow()
                                        || !TextUtils.equals(imageKey, (String) image.getTag())) return;
                                loadEpisodeDrawerThumbnail(image, episode, nextRetry);
                            }, EPISODE_ARTWORK_RETRY_DELAY_MS * nextRetry);
                        }
                        return;
                    }
                    Bitmap result = bitmap;
                    main.post(() -> {
                        if (load.isCancelled() || episodeDrawerPanel == null
                                || generation != episodeArtworkGeneration
                                || !TextUtils.equals(imageKey, (String) image.getTag())) return;
                        image.setImageTintList(null);
                        image.setImageDrawable(null);
                        image.setImageBitmap(result);
                    });
                } finally {
                    removeEpisodeDrawerThumbnailLoad(image, load);
                }
            });
            load.setFuture(future);
        } catch (RuntimeException busy) {
            removeEpisodeDrawerThumbnailLoad(image, load);
            load.cancel();
            // Missing episode art keeps the neutral dark tile under its metadata overlay.
        }
    }

    private ArtworkRepository.Candidate episodeArtworkCandidate(PlaybackRequest expectedRequest,
            PlaybackRequest.EpisodeMetadata artworkEpisode, ArtworkRepository.Role role,
            String rawUrl, boolean tmdbOnly) {
        if (expectedRequest == null || TextUtils.isEmpty(rawUrl)) return null;
        try {
            String headerOrigin = TextUtils.equals(rawUrl,
                    expectedRequest.media.providerFallbackArtworkUrl)
                    ? expectedRequest.media.providerFallbackArtworkUrl
                    : artworkEpisode == null ? ""
                            : artworkEpisode.providerArtworkHeaderOrigin;
            return tmdbOnly
                    ? ArtworkRepository.Candidate.tmdb(role, expectedRequest.media.providerId,
                            rawUrl)
                    : ArtworkRepository.Candidate.provider(role,
                            expectedRequest.media.providerId, rawUrl,
                            headerOrigin,
                            expectedRequest.media.posterHeaders);
        } catch (IllegalArgumentException invalidArtwork) {
            return null;
        }
    }

    private boolean hasRetainedTitleArtworkForProfile(PlaybackRequest expectedRequest) {
        if (expectedRequest == null) return false;
        String preferredSeriesArtwork = expectedRequest.media.resumeArtworkRef;
        return ArtworkRepository.isLibraryReferenceForProfile(expectedRequest.profileId,
                preferredSeriesArtwork)
                && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                        preferredSeriesArtwork);
    }

    private Bitmap downloadEpisodeArtwork(ArtworkRepository.Candidate candidate,
            EpisodeArtworkLoad load, PlaybackRequest expectedRequest,
            PlaybackRequest.EpisodeMetadata episode) {
        if (candidate == null || load == null) return null;
        String rawUrl = candidate.url();
        boolean tmdbOnly = !candidate.isProviderSource();
        boolean safeInitialUrl = tmdbOnly
                ? PlaybackRequest.isSafeTmdbEpisodeArtworkUrl(rawUrl)
                : PlaybackRequest.isSafeProviderEpisodeArtworkUrl(rawUrl);
        if (!safeInitialUrl || load.isCancelled()) return null;
        byte[] imageBytes = ArtworkRepository.fetch(candidate, MAX_EPISODE_STILL_LOAD_MS,
                new ArtworkRepository.FetchObserver() {
                    @Override public boolean isCancelled() { return load.isCancelled(); }
                    @Override public void onConnectionOpened(HttpURLConnection connection) {
                        load.attachConnection(connection);
                    }
                    @Override public void onConnectionClosed(HttpURLConnection connection) {
                        load.clearConnection(connection);
                    }
                });
        if (imageBytes == null || load.isCancelled()) return null;
        Bitmap bitmap = decodeEpisodeDrawerArtwork(imageBytes);
        if (bitmap != null && !load.isCancelled()) {
            retainCurrentEpisodeArtwork(expectedRequest, episode, candidate, imageBytes);
        }
        return bitmap;
    }

    private Bitmap decodeEpisodeDrawerArtwork(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_EPISODE_STILL_BYTES) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / options.inSampleSize > 640
                || bounds.outHeight / options.inSampleSize > 360) {
            options.inSampleSize *= 2;
        }
        try {
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (RuntimeException malformedImage) {
            return null;
        }
    }

    private Bitmap loadRetainedEpisodeArtwork(String reference) {
        if (!PlaybackRequest.isSafeLibraryArtworkReference(reference)) return null;
        String encoded = reference.substring("orbit-library-artwork:".length());
        String profileHash = encoded.substring(0, 64);
        String digest = encoded.substring(65);
        File file = new File(new File(new File(getFilesDir(), "provider-library-artwork"),
                profileHash), digest + ".img");
        if (!file.isFile() || file.length() <= 0L || file.length() > MAX_EPISODE_STILL_BYTES) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / options.inSampleSize > 640
                || bounds.outHeight / options.inSampleSize > 360) {
            options.inSampleSize *= 2;
        }
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        } catch (RuntimeException malformedImage) {
            return null;
        }
    }

    private boolean hasRetainedEpisodeArtwork(String reference) {
        if (!PlaybackRequest.isSafeLibraryArtworkReference(reference)) return false;
        String encoded = reference.substring("orbit-library-artwork:".length());
        String profileHash = encoded.substring(0, 64);
        String digest = encoded.substring(65);
        File file = new File(new File(new File(getFilesDir(), "provider-library-artwork"),
                profileHash), digest + ".img");
        return file.isFile() && file.length() > 0L
                && file.length() <= MAX_EPISODE_STILL_BYTES;
    }

    private final class EpisodeDrawerAdapter
            extends RecyclerView.Adapter<EpisodeDrawerViewHolder> {
        private List<PlaybackRequest.EpisodeCatalogueItem> items =
                Collections.emptyList();

        EpisodeDrawerAdapter() { items = visibleEpisodeDrawerItems(); }

        void refresh() {
            int previousCount = items.size();
            items = visibleEpisodeDrawerItems();
            int updatedCount = items.size();
            int sharedCount = Math.min(previousCount, updatedCount);
            if (sharedCount > 0) notifyItemRangeChanged(0, sharedCount);
            if (updatedCount > previousCount) {
                notifyItemRangeInserted(previousCount, updatedCount - previousCount);
            } else if (updatedCount < previousCount) {
                notifyItemRangeRemoved(updatedCount, previousCount - updatedCount);
            }
        }

        int indexForCurrentEpisode() {
            if (request == null) return -1;
            for (int index = 0; index < items.size(); index++) {
                if (request.episode.id.equals(items.get(index).episode.id)) return index;
            }
            return -1;
        }

        int firstPlayableIndex() {
            for (int index = 0; index < items.size(); index++) {
                if (items.get(index).isPlayable()) return index;
            }
            return -1;
        }

        @Override public EpisodeDrawerViewHolder onCreateViewHolder(ViewGroup parent,
                int viewType) {
            LinearLayout row = new LinearLayout(OrbitPlayerActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            RecyclerView.LayoutParams rowParams = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(10);
            row.setLayoutParams(rowParams);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setClickable(true);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            row.setPadding(0, 0, 0, 0);

            EpisodeDrawerArtworkFrame artworkFrame = new EpisodeDrawerArtworkFrame(
                    OrbitPlayerActivity.this);
            GradientDrawable artworkBackground = new GradientDrawable();
            artworkBackground.setColor(0xFF18302F);
            artworkBackground.setCornerRadius(dp(5));
            artworkFrame.setBackground(artworkBackground);
            artworkFrame.setClipToOutline(true);
            ImageView artwork = new ImageView(OrbitPlayerActivity.this);
            artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artwork.setBackgroundColor(0xFF18302F);
            artworkFrame.addView(artwork, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams artworkParams = new LinearLayout.LayoutParams(
                    dp(170), dp(96));
            row.addView(artworkFrame, artworkParams);

            View scrim = new View(OrbitPlayerActivity.this);
            GradientDrawable scrimGradient = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0xAA05090C, 0x1805090C, 0xE805090C});
            scrim.setBackground(scrimGradient);
            scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            artworkFrame.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

            LinearLayout overlay = new LinearLayout(OrbitPlayerActivity.this);
            overlay.setOrientation(LinearLayout.VERTICAL);
            overlay.setPadding(dp(8), dp(6), dp(8), dp(6));
            overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            artworkFrame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

            TextView coordinate = text("", 10, Color.WHITE, true);
            coordinate.setSingleLine(true);
            coordinate.setEllipsize(TextUtils.TruncateAt.END);
            coordinate.setShadowLayer(dp(2), 0, dp(1), Color.BLACK);
            overlay.addView(coordinate, new LinearLayout.LayoutParams(-1, -2));

            TextView title = text("", 12, Color.WHITE, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setShadowLayer(dp(2), 0, dp(1), Color.BLACK);
            overlay.addView(title, new LinearLayout.LayoutParams(-1, -2));

            View spacer = new View(OrbitPlayerActivity.this);
            overlay.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

            TextView caption = text("", 9, 0xFFE1E7E8, false);
            caption.setMaxLines(2);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            caption.setShadowLayer(dp(2), 0, dp(1), Color.BLACK);
            overlay.addView(caption, new LinearLayout.LayoutParams(-1, -2));

            View focusUnderline = new View(OrbitPlayerActivity.this);
            focusUnderline.setBackgroundColor(TEAL);
            focusUnderline.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams underlineParams = new LinearLayout.LayoutParams(
                    dp(170), dp(3));
            underlineParams.topMargin = dp(7);
            row.addView(focusUnderline, underlineParams);
            return new EpisodeDrawerViewHolder(row, artworkFrame, artwork, focusUnderline,
                    coordinate, title, caption);
        }

        @Override public void onBindViewHolder(EpisodeDrawerViewHolder holder, int position) {
            PlaybackRequest.EpisodeCatalogueItem item = items.get(position);
            boolean current = request != null && request.episode.id.equals(item.episode.id);
            String coordinate = item.episode.season < 1
                    ? "Specials" : "S" + item.episode.season;
            if (item.episode.number > 0) coordinate += " · E" + item.episode.number;
            holder.coordinate.setText(coordinate);
            holder.title.setText(item.episode.title.isEmpty()
                    ? "Episode " + (item.episode.number > 0 ? item.episode.number : position + 1)
                    : item.episode.title);
            String overview = item.episode.overview == null ? "" : item.episode.overview.trim();
            holder.caption.setText(overview.isEmpty()
                    ? current ? "Now playing"
                    : item.isPlayable() ? "Select to play" : "Playback unavailable"
                    : overview);
            holder.caption.setTextColor(overview.isEmpty() && current ? TEAL : 0xFFE1E7E8);
            holder.row.setAlpha(item.isPlayable() || current ? 1f : 0.58f);
            holder.row.setBackground(episodeDrawerCardBackground(current));
            holder.row.setContentDescription(coordinate + ", " + holder.title.getText()
                    + (overview.isEmpty() ? current ? ", now playing"
                            : item.isPlayable() ? ", select to play"
                                    : ", playback unavailable" : ", " + overview));
            holder.focusUnderline.setVisibility(holder.row.hasFocus() ? View.VISIBLE : View.INVISIBLE);
            holder.row.setOnFocusChangeListener((view, focused) -> {
                holder.focusUnderline.setVisibility(focused ? View.VISIBLE : View.INVISIBLE);
            });
            holder.row.setOnClickListener(view -> selectEpisodeFromDrawer(item));
            loadEpisodeDrawerThumbnail(holder.artwork, item.episode);
            holder.row.setNextFocusUpId(selectedEpisodeDrawerSeasonChoiceId());
        }

        @Override public void onViewRecycled(EpisodeDrawerViewHolder holder) {
            cancelEpisodeDrawerThumbnailLoad(holder.artwork);
            holder.artwork.setTag(null);
            super.onViewRecycled(holder);
        }

        @Override public int getItemCount() { return items.size(); }
    }

    private static final class EpisodeDrawerArtworkFrame extends FrameLayout {
        EpisodeDrawerArtworkFrame(Context context) { super(context); }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            if (widthMode == MeasureSpec.UNSPECIFIED) {
                width = MeasureSpec.getSize(heightMeasureSpec) * 16 / 9;
            }
            int height = Math.round(width * 9f / 16f);
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    private static final class EpisodeDrawerViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout row;
        final FrameLayout artworkFrame;
        final ImageView artwork;
        final View focusUnderline;
        final TextView coordinate;
        final TextView title;
        final TextView caption;
        EpisodeDrawerViewHolder(LinearLayout row, FrameLayout artworkFrame, ImageView artwork,
                View focusUnderline, TextView coordinate, TextView title, TextView caption) {
            super(row);
            this.row = row;
            this.artworkFrame = artworkFrame;
            this.artwork = artwork;
            this.focusUnderline = focusUnderline;
            this.coordinate = coordinate;
            this.title = title;
            this.caption = caption;
        }
    }

    private ImageView playerNavigationGlyph(Drawable glyph, int width, int height) {
        ImageView image = new ImageView(this);
        image.setImageDrawable(glyph);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        image.setFocusable(false);
        image.setClickable(false);
        image.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        return image;
    }

    private RippleDrawable playerIconRipple() {
        return new RippleDrawable(ColorStateList.valueOf(0x80FFFFFF), null, oval(Color.WHITE));
    }

    private void stylePlayerActionButton(Button button) {
        if (television) {
            button.setMinHeight(dp(33));
            button.setPadding(dp(10), dp(1), dp(10), dp(1));
            return;
        }
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        PhonePlayerChrome.styleAction(button, false, 10);
        button.setSingleLine(true);
        button.setEllipsize(null);
    }

    private void stylePlaybackPromptButton(TextView button) {
        button.setAllCaps(false);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setTextColor(TEXT);
        button.setTextSize(television ? 14 : 12);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setGravity(Gravity.CENTER);
        button.setBackgroundResource(R.drawable.orbit_focus_button);
    }

    private LinearLayout.LayoutParams playerIconLayoutParams(int horizontalMargin) {
        int size = dp(television ? 32 : 48);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
        params.leftMargin = dp(horizontalMargin);
        params.rightMargin = dp(horizontalMargin);
        return params;
    }

    private LinearLayout.LayoutParams playerActionLayoutParams(int horizontalMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(television ? 33 : 48));
        params.leftMargin = dp(horizontalMargin);
        params.rightMargin = dp(horizontalMargin);
        return params;
    }

    private LinearLayout.LayoutParams fixedTransportLayout(int diameter, int horizontalMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(diameter), dp(diameter));
        params.leftMargin = dp(horizontalMargin);
        params.rightMargin = dp(horizontalMargin);
        return params;
    }

    private void cycleTelevisionPlaybackSpeed() {
        if (!television || player == null) return;
        float[] speeds = {0.75f, 1f, 1.25f, 1.5f};
        int current = 1;
        for (int i = 0; i < speeds.length; i++) {
            if (Math.abs(speeds[i] - playbackSpeed) < 0.001f) {
                current = i;
                break;
            }
        }
        playbackSpeed = speeds[(current + 1) % speeds.length];
        player.setPlaybackParameters(
                new androidx.media3.common.PlaybackParameters(playbackSpeed, 1f));
        updateTelevisionSpeedButton();
    }

    private void updateTelevisionSpeedButton() {
        if (televisionSpeedButton == null) return;
        String value = currentPlaybackSpeedLabel();
        televisionSpeedButton.setText(getString(R.string.player_speed_value, value));
        televisionSpeedButton.setContentDescription(
                "Playback speed " + value + ". Activate to cycle playback speed.");
    }

    private void cycleTelevisionScreenFit() {
        if (!television || playerView == null) return;
        int[] modes = {AspectRatioFrameLayout.RESIZE_MODE_FIT,
                AspectRatioFrameLayout.RESIZE_MODE_FILL,
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM};
        int current = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == screenFitMode) {
                current = i;
                break;
            }
        }
        screenFitMode = modes[(current + 1) % modes.length];
        playerView.setResizeMode(screenFitMode);
        updateTelevisionFitButton();
    }

    private void updateTelevisionFitButton() {
        if (televisionFitButton == null) return;
        String value = screenFitLabel();
        televisionFitButton.setText(value);
        televisionFitButton.setContentDescription(
                "Screen fit is " + value + ". Activate to cycle screen fit.");
    }

    private void updateTelevisionSubtitleDelayButton() {
        if (televisionSubtitleDelayButton == null) return;
        String label = televisionSubtitleDelayLabel();
        televisionSubtitleDelayButton.setText(label);
        televisionSubtitleDelayButton.setContentDescription(
                "Subtitle delay, " + subtitleDelayHintLabel() + ". Activate to adjust.");
    }

    private String televisionSubtitleDelayLabel() {
        if (subtitleDelayMs == 0L) return "Subs 0.00s";
        String sign = subtitleDelayMs > 0L ? "+" : "−";
        String value = String.format(Locale.ROOT, "%.2fs",
                Math.abs(subtitleDelayMs) / 1000f);
        return "Subs " + sign + value;
    }

    private void openTelevisionSubtitleDelayDialog() {
        if (!television || player == null || playerView == null) return;
        if (televisionSubtitleDelayDialog != null && televisionSubtitleDelayDialog.isShowing()) return;
        main.removeCallbacks(hideControlsTask);

        Dialog dialog = new Dialog(this);
        televisionSubtitleDelayDialog = dialog;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(14), dp(20), dp(16));
        panel.setBackground(roundRect(SURFACE, dp(television ? 0 : 17)));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Subtitle delay", 19, TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button close = button("×", v -> dialog.dismiss());
        close.setContentDescription("Close subtitle delay controls");
        header.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));
        panel.addView(header);

        televisionSubtitleDelayValue = text(subtitleDelayHintLabel(), 13, MUTED, false);
        televisionSubtitleDelayValue.setGravity(Gravity.CENTER);
        panel.addView(televisionSubtitleDelayValue, marginParams(-1, -2, 0, dp(4), 0, dp(10)));

        LinearLayout adjustments = new LinearLayout(this);
        adjustments.setGravity(Gravity.CENTER);
        Button decrease = button("−0.25s", v -> adjustSubtitleDelay(-250L));
        decrease.setContentDescription("Move subtitles earlier by 0.25 seconds");
        adjustments.addView(decrease, new LinearLayout.LayoutParams(-2, dp(46)));
        Button increase = button("+0.25s", v -> adjustSubtitleDelay(250L));
        increase.setContentDescription("Move subtitles later by 0.25 seconds");
        LinearLayout.LayoutParams increaseParams = new LinearLayout.LayoutParams(-2, dp(46));
        increaseParams.leftMargin = dp(8);
        adjustments.addView(increase, increaseParams);
        panel.addView(adjustments);

        Button reset = button("Reset", v -> setSubtitleDelay(0L));
        reset.setContentDescription("Reset subtitle delay");
        panel.addView(reset, marginParams(-1, dp(46), 0, dp(8), 0, 0));

        dialog.setContentView(panel);
        dialog.setCancelable(true);
        dialog.setOnDismissListener(ignored -> {
            if (televisionSubtitleDelayDialog == dialog) televisionSubtitleDelayDialog = null;
            televisionSubtitleDelayValue = null;
            main.post(() -> {
                Button returnFocus = televisionSubtitleDelayButton;
                if (!isFinishing() && !isDestroyed() && returnFocus != null
                        && returnFocus.isShown()) returnFocus.requestFocus();
            });
            scheduleControlsHide();
        });
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            applyImmersiveSystemBars(window);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.28f;
            lp.width = Math.min(dp(420), Math.round(
                    getResources().getDisplayMetrics().widthPixels * 0.70f));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.x = 0;
            lp.y = dp(104);
            window.setAttributes(lp);
            window.setLayout(lp.width, lp.height);
        }
        decrease.requestFocus();
    }

    private String subtitleDelayHintLabel() {
        if (subtitleDelayMs == 0L) return "At video timing";
        String sign = subtitleDelayMs > 0L ? "+" : "−";
        return sign + String.format(Locale.ROOT, "%.2f seconds", Math.abs(subtitleDelayMs) / 1000f);
    }

    private String phoneSubtitleDelayValueLabel() {
        String sign = subtitleDelayMs > 0L ? "+" : subtitleDelayMs < 0L ? "−" : "";
        return sign + String.format(Locale.ROOT, "%.2fs", Math.abs(subtitleDelayMs) / 1000f);
    }

    private String phoneSubtitleDelayDescription() {
        return "Subtitle delay, " + subtitleDelayHintLabel().toLowerCase(Locale.ROOT);
    }

    private void adjustSubtitleDelay(long deltaMs) {
        setSubtitleDelay(Math.max(-10_000L, Math.min(10_000L, subtitleDelayMs + deltaMs)));
    }

    private void setSubtitleDelay(long delayMs) {
        long normalized = SubtitleTimelineShift.normalizeDelayMs(delayMs);
        if (normalized == subtitleDelayMs) return;
        boolean resumePlayback = player != null && player.isPlaying();
        long resumePositionMs = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
        String selected = subtitlesEnabled ? selectedSubtitleId : "";
        subtitleDelayMs = normalized;
        if (phoneSubtitleDelayValue != null) {
            phoneSubtitleDelayValue.setText(phoneSubtitleDelayValueLabel());
            phoneSubtitleDelayValue.setContentDescription(phoneSubtitleDelayDescription());
        }
        if (televisionSubtitleDelayValue != null) {
            televisionSubtitleDelayValue.setText(subtitleDelayHintLabel());
        }
        updateTelevisionSubtitleDelayButton();
        if (selectedSubtitleId.startsWith("external:") && currentSource != null
                && !hasSubtitleId(currentSource, selectedSubtitleId.substring("external:".length()))) {
            selected = "";
        }
        if (player != null && currentSource != null && player.getPlaybackState() == Player.STATE_READY) {
            if (!selected.isEmpty()) pendingSubtitleId = selected;
            loadSource(currentSource, resumePositionMs, resumePlayback);
            showStatus("Subtitle timing updated.");
            main.postDelayed(this::hideStatus, 1600L);
        }
    }

    private void cyclePlaybackSpeed() {
        if (player == null) return;
        float[] speeds = {1f, 1.25f, 1.5f, 0.75f};
        int current = 0;
        for (int i = 0; i < speeds.length; i++) {
            if (Math.abs(speeds[i] - playbackSpeed) < 0.001f) {
                current = i;
                break;
            }
        }
        playbackSpeed = speeds[(current + 1) % speeds.length];
        player.setPlaybackParameters(
                new androidx.media3.common.PlaybackParameters(playbackSpeed, 1f));
        updatePhonePlaybackSpeedButton();
    }

    private void updatePhonePlaybackSpeedButton() {
        if (phonePlaybackSpeedButton == null) return;
        String value = currentPlaybackSpeedLabel();
        phonePlaybackSpeedButton.setText(value);
        androidx.appcompat.widget.TooltipCompat.setTooltipText(phonePlaybackSpeedButton, "Playback speed: " + value);
        phonePlaybackSpeedButton.setContentDescription(
                "Playback speed is " + value + ". Tap to cycle playback speed.");
    }

    private void cycleScreenFit() {
        if (playerView == null) return;
        int[] modes = {AspectRatioFrameLayout.RESIZE_MODE_FIT,
                AspectRatioFrameLayout.RESIZE_MODE_FILL,
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM};
        int current = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == screenFitMode) {
                current = i;
                break;
            }
        }
        screenFitMode = modes[(current + 1) % modes.length];
        playerView.setResizeMode(screenFitMode);
        updatePhoneScreenFitButton();
    }

    private void updatePhoneScreenFitButton() {
        if (phoneScreenFitButton == null) return;
        String value = screenFitLabel();
        phoneScreenFitButton.setText("");
        PhonePlayerChrome.actionIcon(phoneScreenFitButton,value.toLowerCase(Locale.ROOT),
                screenFitMode == AspectRatioFrameLayout.RESIZE_MODE_FIT ? TEXT : TEAL);
        androidx.appcompat.widget.TooltipCompat.setTooltipText(phoneScreenFitButton, "Screen fit: " + value);
        phoneScreenFitButton.setContentDescription(
                "Screen fit is " + value + ". Tap to cycle screen fit.");
    }

    private String currentPlaybackSpeedLabel() {
        if (Math.abs(playbackSpeed - 0.75f) < 0.001f) return "0.75×";
        if (Math.abs(playbackSpeed - 1.25f) < 0.001f) return "1.25×";
        if (Math.abs(playbackSpeed - 1.5f) < 0.001f) return "1.5×";
        return "1×";
    }

    private String screenFitLabel() {
        if (screenFitMode == AspectRatioFrameLayout.RESIZE_MODE_FILL) return "Fill";
        if (screenFitMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) return "Zoom";
        return "Fit";
    }

    private void togglePlayPause() {
        if (player == null) return;
        // isPlaying is false during buffering even when playback is intended.
        if (television ? player.isPlaying() : player.getPlayWhenReady()) player.pause();
        else player.play();
        setControlsVisible(true);
    }

    private void updatePlayPauseButton(boolean isPlaying) {
        if (playPauseButton == null) return;
        if (!television && player != null) isPlaying = player.getPlayWhenReady();
        playPauseButton.setText(isPlaying ? "Ⅱ" : "▶");
        playPauseButton.setContentDescription(isPlaying ? "Pause playback" : "Resume playback");
        playPauseButton.setSelected(isPlaying);
    }

    private void setControlsVisible(boolean visible) {
        if (root == null || topBar == null) return;
        if (!visible && seeking) finishSeekPreviewScrub();
        controlsVisible = visible;
        int visibility = visible ? View.VISIBLE : View.GONE;
        controlsScrim.setVisibility(visibility);
        topBar.setVisibility(visibility);
        bottomBar.setVisibility(visibility);
        if (centerControls != null) {
            centerControls.setVisibility(visible && player != null && !player.isPlaying()
                    ? View.VISIBLE : visibility);
        }
        infoView.setVisibility(View.GONE);
        updateTelevisionMetadataVisibility();
        if (visible) {
            updateTimeAndPrompts();
            scheduleTimelineRefresh();
            scheduleControlsHide();
            if (television) {
                main.post(this::restoreTelevisionPlayerFocus);
            }
        } else {
            main.removeCallbacks(hideControlsTask);
            main.removeCallbacks(timelineRefreshTask);
        }
    }

    private boolean shouldRefreshTimeline() {
        return PlayerTimelineRefreshPolicy.shouldRefresh(
                player != null && player.isPlaying(), controlsVisible, activityResumed);
    }

    private void scheduleTimelineRefresh() {
        main.removeCallbacks(timelineRefreshTask);
        if (shouldRefreshTimeline()) {
            main.postDelayed(timelineRefreshTask, PlayerTimelineRefreshPolicy.refreshIntervalMs());
        }
    }

    private void scheduleControlsHide() {
        main.removeCallbacks(hideControlsTask);
        if (player != null && player.isPlaying() && !hasOpenDialog()) {
            main.postDelayed(hideControlsTask, CONTROL_TIMEOUT_MS);
        }
    }

    private void restoreTelevisionPlayerFocus() {
        if (!television || root == null || hasOpenDialog()) return;
        restorePendingNavigationFocus();
        if (restoreNextEpisodeFocus || restoreRestartFocus) return;

        View focused = root.findFocus();
        if (focused != null && focused != root && focused.isShown()
                && focused.isEnabled() && focused.isFocusable()) return;

        if (playPauseButton != null && playPauseButton.isShown()
                && playPauseButton.isEnabled() && playPauseButton.isFocusable()) {
            playPauseButton.requestFocus();
        }
    }

    private boolean hasOpenDialog() {
        return episodeDrawerPanel != null
                || (sourcesDialog != null && sourcesDialog.isShowing())
                || (audioTracksDialog != null && audioTracksDialog.isShowing())
                || (televisionSubtitleDelayDialog != null
                        && televisionSubtitleDelayDialog.isShowing());
    }

    private void saveProgress() {
        saveProgress(-1L);
    }

    private void saveProgressAt(long positionMs) {
        saveProgress(Math.max(0L, positionMs));
    }

    private void saveProgress(long positionMsOverride) {
        if (player == null || request == null || request.ephemeral || libraryStore == null
                || continuationCompletionPersisted || !startedForCurrentItem
                || (resumeSourceBindingActive && !resumeHasReachedReady)
                || "LIVE".equalsIgnoreCase(request.media.mediaType)) return;
        long duration = Math.max(0L, player.getDuration());
        long position = positionMsOverride >= 0L ? positionMsOverride : Math.max(0L, player.getCurrentPosition());
        if (player.getPlaybackState() == Player.STATE_READY
                || player.getPlaybackState() == Player.STATE_ENDED) {
            boolean complete = PlaybackCompletionPolicy.reachesThreshold(position, duration);
            if (!complete) {
                // Only explicit request metadata is trusted for early credits completion.
                for (PlaybackRequest.SkipSegment segment : request.skipSegments) {
                    if ("credits".equals(segment.kind) && PlaybackCompletionPolicy.reachesEndCredits(
                            position, duration, segment.startMs, segment.endMs)) {
                        complete = true;
                        break;
                    }
                }
            }
            if (complete && persistContinuationCompletion()) return;
        }
        try {
            SavedTitle title = new SavedTitle(request.media.stableId, request.media.providerId,
                    request.media.title, request.media.mediaType, request.media.detailUrl,
                    request.media.posterUri,
                    request.media.year, request.media.summary, request.media.creator);
            String preferredTmdbReference = retainedEpisodeStillReference(request,
                    request.episode.tmdbStillUrl, true);
            String resumeArtworkRef = !TextUtils.isEmpty(preferredTmdbReference)
                    ? preferredTmdbReference : ArtworkRepository.isLibraryReferenceForProfile(
                    request.profileId, request.episode.artworkRef)
                    && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                            request.episode.artworkRef) ? request.episode.artworkRef : "";
            if (TextUtils.isEmpty(resumeArtworkRef) && isPendingEpisodeArtworkFor(request)) {
                resumeArtworkRef = retainedResumeEpisodeArtwork.reference;
            }
            if (TextUtils.isEmpty(resumeArtworkRef)
                    && ArtworkRepository.isLibraryReferenceForProfile(request.profileId,
                            request.media.resumeArtworkRef)
                    && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                            request.media.resumeArtworkRef)) {
                resumeArtworkRef = request.media.resumeArtworkRef;
            }
            if (TextUtils.isEmpty(resumeArtworkRef)
                    && ArtworkRepository.isLibraryReferenceForProfile(request.profileId,
                            request.media.posterUri)
                    && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                            request.media.posterUri)) {
                resumeArtworkRef = request.media.posterUri;
            }
            SavedTitle existing = libraryStore.getPlaybackProgress(request.profileId, request.media.stableId);
            if (existing != null && TextUtils.equals(existing.sourceId, request.media.providerId)
                    && progressMatchesEpisode(existing, request.episode)) {
                resumeArtworkRef = preferredResumeArtwork(request, existing.resumeArtworkRef, resumeArtworkRef);
            }
            boolean recorded = libraryStore.recordPlaybackProgress(request.profileId, title, position, duration,
                    request.episode.id, request.episode.title, request.episode.season,
                    request.episode.number, TextUtils.isEmpty(resumeArtworkRef) ? null : resumeArtworkRef,
                    readySourceFingerprint());
            if (recorded) {
                com.auras.orbit.tvhome.TvHomeIntegration.schedule(this);
                if ("MOVIE".equalsIgnoreCase(request.media.mediaType)) queueMovieResumeArtworkFetch(request);
                else if ("SERIES".equalsIgnoreCase(request.media.mediaType)) {
                    if (TextUtils.isEmpty(resumeArtworkRef)) queueMissingContinuationArtwork(request, request.episode);
                    else queueResumeEpisodeArtworkFetch(request);
                }
            }
            if (recorded && "orbit-torrent".equals(request.media.providerId)
                    && duration > 0L && position >= duration
                    && libraryStore.getSavedTitle(request.profileId, request.media.stableId) == null) {
                TorrentLibraryStore.remove(this, request.profileId, request.media.stableId);
            }
        } catch (RuntimeException ignored) {
            // A malformed or unavailable local record must not take the player down.
        }
    }

    /** Null preserves the previous binding until the currently loaded source has reached READY. */
    private String readySourceFingerprint() {
        if (player == null || currentSource == null) return null;
        int state = player.getPlaybackState();
        if (state != Player.STATE_READY && state != Player.STATE_ENDED) return null;
        MediaItem item = player.getCurrentMediaItem();
        if (item == null || !currentSource.id.equals(item.mediaId)) return null;
        return request == null ? null : ContinueResumeTarget.fingerprintForProgressSource(
                currentSource, request.media.providerId);
    }

    private String retainedEpisodeStillReference(PlaybackRequest expectedRequest,
            String artworkUrl, boolean tmdbOnly) {
        if (expectedRequest == null || expectedRequest.episode == null
                || TextUtils.isEmpty(artworkUrl)) return "";
        ArtworkRepository.Candidate candidate = episodeArtworkCandidate(expectedRequest,
                expectedRequest.episode, ArtworkRepository.Role.EPISODE_STILL,
                artworkUrl, tmdbOnly);
        if (candidate == null) return "";
        String reference = ArtworkRepository.libraryReference(expectedRequest.profileId,
                candidate);
        return ArtworkRepository.isLibraryReferenceForProfile(expectedRequest.profileId,
                reference) && ArtworkRepository.isRetainedFileAvailable(getApplicationContext(),
                        reference) ? reference : "";
    }

    private void finishPlayback(StopReason reason) {
        clearTvLinkDiscovery();
        cancelDeferredTrailerResolution();
        cancelNextLinkPreload();
        cancelRecoveryLinks();
        cancelInitialProviderLinkResolutionForEpisodeTransition();
        if (activityStopNotified) {
            if (!isFinishing()) {
                finish();
            }
            return;
        }
        boolean completionAlreadyRecorded = currentEpisodeCompletionRecorded;
        if (!completionAlreadyRecorded) {
            if (reason == StopReason.COMPLETED) persistContinuationCompletion();
            else saveProgress();
            sendObserverProgress();
            notifyObserverStopped(continuationCompletionPersisted && reason == StopReason.USER_EXIT
                    ? StopReason.COMPLETED : reason);
        }
        cancelQueuedEpisodeResolution();
        activityStopNotified = true;
        if (request != null) unregisterPlaybackObserver(request.observerKey);
        if (player != null) player.pause();
        dismissSourcesDialog();
        releaseTorrentPlaybackSession();
        cancelLiveNetworkRetry();
        finish();
    }

    private void releaseTorrentPlaybackSession() {
        if (releaseProviderTorrentSession()) {
            // The Session handle proves ownership. A later hash-only observer callback must not
            // release another Activity's playback of the same torrent.
            return;
        }
        boolean orbitHandoffRecognized = false;
        for (PlaybackRequest.Source retained : exactTorrentReleaseSources) {
            OrbitTorrentEngine.StreamSessionRelease handoffRelease =
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            this, retained.uri, retained.headers);
            if (handoffRelease != OrbitTorrentEngine.StreamSessionRelease.NOT_ORBIT_STREAM) {
                orbitHandoffRecognized = true;
                torrentSessionCleanupAttempted = true;
                if (handoffRelease == OrbitTorrentEngine.StreamSessionRelease.SCHEDULED) {
                    torrentSessionReleased = true;
                }
            }
        }
        if (orbitHandoffRecognized || torrentSessionReleased || torrentSessionCleanupAttempted
                || request == null || request.media == null
                || !("magnetz".equals(request.media.providerId)
                    || "orbit-torrent".equals(request.media.providerId))) return;
        if (currentSource != null && OrbitTorrentEngine.isCurrentOrbitStreamUri(currentSource.uri)) {
            // This source shape is Orbit-owned even when its credentials are malformed. Do not
            // fall through to a stable-id hash release without an exact capability.
            OrbitTorrentEngine.StreamSessionRelease outcome =
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            this, currentSource.uri, currentSource.headers);
            if (outcome != OrbitTorrentEngine.StreamSessionRelease.NOT_ORBIT_STREAM) {
                torrentSessionCleanupAttempted = true;
                if (outcome == OrbitTorrentEngine.StreamSessionRelease.SCHEDULED) {
                    torrentSessionReleased = true;
                }
            }
            return;
        }
        String stableId = request.media.stableId;
        String prefix = "torrent-btih-";
        if (stableId == null || !stableId.startsWith(prefix)) return;
        String torrentIdentity = stableId.substring(prefix.length());
        if (torrentIdentity.length() < 40) return;
        String infoHash = torrentIdentity.substring(0, 40);
        if (!infoHash.matches("(?i)[0-9a-f]{40}")
                || (torrentIdentity.length() > 40 && torrentIdentity.charAt(40) != '-')) return;
        try {
            if (OrbitTorrentEngine.releaseByInfoHash(this, infoHash)) torrentSessionReleased = true;
            torrentSessionCleanupAttempted = true;
        } catch (RuntimeException ignored) {
            // Best-effort cleanup must not prevent player exit.
        }
    }

    private void dismissSourcesDialog() {
        if (sourcesDialog != null) {
            Dialog dialog = sourcesDialog;
            providerSourceRefreshGeneration++;
            sourcesDialog = null;
            providerSourceRows = null;
            providerSourceAdapter = null;
            providerSourceLayoutManager = null;
            providerSubtitleRows = null;
            providerSelectionCaption = null;
            providerSourceHeading = null;
            providerDialogApplyButtonId = View.NO_ID;
            rememberProviderSubtitleRows(null);
            if (dialog.isShowing()) dialog.dismiss();
        }
        if (audioTracksDialog != null) {
            Dialog dialog = audioTracksDialog;
            audioTracksDialog = null;
            if (dialog.isShowing()) dialog.dismiss();
        }
        if (televisionSubtitleDelayDialog != null) {
            Dialog dialog = televisionSubtitleDelayDialog;
            televisionSubtitleDelayDialog = null;
            if (dialog.isShowing()) dialog.dismiss();
        }
    }

    private void notifyObserverReady() { notifyObserver(observer -> observer.onPlaybackReady(snapshot())); }
    private void notifyObserverStarted() { notifyObserver(observer -> observer.onPlaybackStarted(snapshot())); }
    private void notifyObserverProgress() { sendObserverProgress(); }
    private void notifyObserverError() { notifyObserver(observer -> observer.onPlaybackError(snapshot())); }
    private void notifyObserverStopped(StopReason reason) {
        if (request == null || request.ephemeral || request.observerKey.isEmpty()) return;
        PlaybackObserver observer = OBSERVERS.get(request.observerKey);
        if (observer == null) return;
        try { observer.onPlaybackStopped(snapshot(), reason); } catch (RuntimeException ignored) { }
    }
    private void sendObserverProgress() { notifyObserver(observer -> observer.onPlaybackProgress(snapshot())); }
    private void notifyObserver(ObserverCall call) {
        if (request == null || request.ephemeral || request.observerKey.isEmpty()) return;
        PlaybackObserver observer = OBSERVERS.get(request.observerKey);
        if (observer == null) return;
        try { call.call(observer); } catch (RuntimeException ignored) { }
    }
    private PlaybackSnapshot snapshot() {
        return new PlaybackSnapshot(request.observerKey, request,
                player == null ? 0L : player.getCurrentPosition(),
                player == null ? 0L : Math.max(0L, player.getDuration()),
                player != null && player.isPlaying());
    }

    private interface ObserverCall { void call(PlaybackObserver observer); }

    private void showStatus(String message) {
        if (statusView == null) return;
        statusView.setText(message);
        statusView.setVisibility(View.VISIBLE);
    }

    private void reportUnrecognizedProviderSubtitle(String sourceId, String subtitleId) {
        if (TextUtils.isEmpty(sourceId) || TextUtils.isEmpty(subtitleId)) return;
        main.post(() -> {
            String key = sourceId + "\n" + subtitleId;
            unrecognizedProviderSubtitleKeys.add(key);
            if (currentSource == null || !sourceId.equals(currentSource.id)) return;
            if ((subtitlesEnabled
                    && TextUtils.equals(selectedSubtitleId, "external:" + subtitleId))
                    || TextUtils.equals(pendingSubtitleId, "external:" + subtitleId)) {
                showStatus("The selected subtitle format could not be identified.");
                main.postDelayed(this::hideStatus, 3500L);
            }
        });
    }

    private void showUnrecognizedProviderSubtitleIfNeeded(String sourceId, String subtitleId) {
        if (TextUtils.isEmpty(sourceId) || TextUtils.isEmpty(subtitleId)) return;
        if (!unrecognizedProviderSubtitleKeys.contains(sourceId + "\n" + subtitleId)) return;
        showStatus("The selected subtitle format could not be identified.");
        main.postDelayed(this::hideStatus, 3500L);
    }

    private void hideStatus() { if (statusView != null) statusView.setVisibility(View.GONE); }

    private void updateTitleAndEpisode() {
        if (request == null) return;
        if (titleView != null) titleView.setText(request.media.title);
        if (episodeView != null && !television) {
            String caption = phoneTitleCaption();
            episodeView.setText(caption);
            episodeView.setVisibility(caption.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (television) {
            updateTelevisionMetadata();
            updateMediaLogo();
        }
        if (bottomEpisodeView != null) {
            bottomEpisodeView.setText(episodeCaption());
            if (television) bottomEpisodeView.setVisibility(View.GONE);
        }
        updateNextEpisodeButton();
    }

    private void updateTelevisionMetadata() {
        if (televisionFactsView == null || televisionSynopsisView == null) return;
        String date = firstDisplayValue(request.episode.airDate, request.media.releaseDate,
                request.media.year);
        String rating = numericScore(firstDisplayValue(
                request.episode.rating, request.media.rating));
        String identity;
        if (request.episode.season > 0 && request.episode.number > 0) {
            identity = String.format(Locale.ROOT, "S%02dE%02d", request.episode.season,
                    request.episode.number);
            if (!request.episode.title.isEmpty()) identity += ": " + request.episode.title;
        } else if (!request.episode.title.isEmpty()) {
            identity = request.episode.title;
        } else {
            identity = request.media.title;
        }
        SpannableStringBuilder facts = new SpannableStringBuilder();
        if (!date.isEmpty()) facts.append(date);
        if (!rating.isEmpty()) {
            if (facts.length() > 0) facts.append("  ·  ");
            int ratingStarStart = facts.length();
            facts.append("★ ");
            facts.setSpan(new ForegroundColorSpan(RATING_STAR_GOLD), ratingStarStart,
                    ratingStarStart + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            facts.append(rating);
        }
        if (facts.length() > 0) facts.append("  ·  ");
        facts.append(identity);
        televisionFactsView.setText(facts);
        boolean hasEpisodeIdentity = !request.episode.id.isEmpty()
                || !request.episode.title.isEmpty() || request.episode.season > 0
                || request.episode.number > 0;
        String episodeOverview = request.episode.overview.trim();
        String synopsis = hasEpisodeIdentity && !episodeOverview.isEmpty()
                ? episodeOverview : request.media.summary;
        televisionSynopsisView.setText(synopsis);
        televisionSynopsisView.setVisibility(synopsis.trim().isEmpty()
                ? View.GONE : View.VISIBLE);
    }

    private void updateTelevisionMetadataVisibility() {
        if (televisionMetadataBlock == null) return;
        boolean pausedWithControls = television && controlsVisible
                && player != null && !player.isPlaying();
        televisionMetadataBlock.setVisibility(pausedWithControls ? View.VISIBLE : View.GONE);
    }

    private static String firstDisplayValue(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (value == null) continue;
            String normalized = value.trim().replace('\n', ' ').replace('\r', ' ');
            if (!normalized.isEmpty()) return normalized;
        }
        return "";
    }

    private static String numericScore(String value) {
        if (TextUtils.isEmpty(value)) return "";
        Matcher matcher = NUMERIC_SCORE.matcher(value);
        return matcher.find() ? matcher.group() : "";
    }

    private void updateMediaLogo() {
        if (!television || mediaLogoView == null || titleView == null || request == null) return;
        String logoUri = request.media.logoUri;
        if (TextUtils.equals(displayedLogoUri, logoUri)) {
            if (TextUtils.isEmpty(logoUri)) titleView.setVisibility(View.VISIBLE);
            return;
        }
        cancelMediaLogoLoad();
        displayedLogoUri = logoUri;
        mediaLogoView.setImageDrawable(null);
        mediaLogoView.setContentDescription(request.media.title + " logo");
        titleView.setVisibility(View.VISIBLE);
        if (TextUtils.isEmpty(logoUri)) return;

        final int generation = logoLoadGeneration;
        final String title = request.media.title;
        final String headerOrigin = request.media.logoHeaderOrigin;
        final Map<String, String> headers = request.media.logoHeaders;
        try {
            logoLoadTask = LOGO_EXECUTOR.submit(() -> {
                Bitmap bitmap = downloadMediaLogo(logoUri, headerOrigin, headers);
                if (bitmap == null) return;
                main.post(() -> {
                    if (generation != logoLoadGeneration || isFinishing()
                            || mediaLogoView == null || !TextUtils.equals(displayedLogoUri, logoUri)) {
                        bitmap.recycle();
                        return;
                    }
                    mediaLogoView.setImageBitmap(bitmap);
                    titleView.setVisibility(View.GONE);
                    logoLoadTask = null;
                });
            });
        } catch (RuntimeException ignored) {
            logoLoadTask = null;
        }
    }

    private Bitmap downloadMediaLogo(String rawUrl, String headerOriginValue,
            Map<String, String> headers) {
        Origin initialOrigin = Origin.parse(rawUrl);
        Origin permittedHeaderOrigin = Origin.parse(headerOriginValue);
        if (initialOrigin == null) return null;
        boolean sendHeaders = "https".equals(initialOrigin.scheme)
                && initialOrigin.sameAs(permittedHeaderOrigin);
        String target = rawUrl;
        for (int redirectCount = 0; redirectCount <= MAX_LOGO_REDIRECTS; redirectCount++) {
            if (Thread.currentThread().isInterrupted()) return null;
            Origin currentOrigin = Origin.parse(target);
            if (currentOrigin == null) return null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(target).openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(5_000);
                connection.setReadTimeout(7_000);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "image/*");
                if (sendHeaders && initialOrigin.sameAs(currentOrigin) && headers != null) {
                    for (Map.Entry<String, String> entry : headers.entrySet()) {
                        connection.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
                logoConnection = connection;
                if (Thread.currentThread().isInterrupted()) return null;
                int status = connection.getResponseCode();
                if (isLogoRedirect(status)) {
                    if (redirectCount == MAX_LOGO_REDIRECTS) return null;
                    String location = connection.getHeaderField("Location");
                    if (TextUtils.isEmpty(location) || location.length() > 8192) return null;
                    URI next = new URI(target).resolve(location);
                    Origin nextOrigin = Origin.parse(next.toString());
                    if (nextOrigin == null) return null;
                    if (!currentOrigin.sameAs(nextOrigin)) sendHeaders = false;
                    target = next.toString();
                    continue;
                }
                if (status < HttpURLConnection.HTTP_OK
                        || status >= HttpURLConnection.HTTP_MULT_CHOICE) return null;
                long declaredLength = contentLength(connection.getHeaderField("Content-Length"));
                if (declaredLength > MAX_LOGO_BYTES) return null;
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted()) return null;
                        if (count > MAX_LOGO_BYTES - total) return null;
                        output.write(buffer, 0, count);
                        total += count;
                    }
                    return decodeMediaLogo(output.toByteArray());
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                    if (logoConnection == connection) logoConnection = null;
                }
            }
        }
        return null;
    }

    private static boolean isLogoRedirect(int status) {
        return status == HttpURLConnection.HTTP_MOVED_PERM
                || status == HttpURLConnection.HTTP_MOVED_TEMP
                || status == HttpURLConnection.HTTP_SEE_OTHER
                || status == 307 || status == 308;
    }

    private static long contentLength(String value) {
        if (TextUtils.isEmpty(value)) return -1L;
        try { return Math.max(-1L, Long.parseLong(value.trim())); }
        catch (NumberFormatException ignored) { return -1L; }
    }

    private static Bitmap decodeMediaLogo(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_LOGO_BYTES) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / options.inSampleSize > 1600
                || bounds.outHeight / options.inSampleSize > 500) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private void cancelMediaLogoLoad() {
        logoLoadGeneration++;
        if (logoLoadTask != null) logoLoadTask.cancel(true);
        logoLoadTask = null;
        HttpURLConnection connection = logoConnection;
        logoConnection = null;
        if (connection != null) connection.disconnect();
    }

    private void updateNextEpisodeButton() {
        if (nextEpisodeButton == null) {
            updateEpisodeCatalogueButton();
            updatePictureInPictureParams();
            return;
        }
        PlaybackRequest.QueueItem next = request == null || request.queue.isEmpty()
                ? null : request.queue.get(0);
        boolean enabled = next != null && queuedEpisodeResolution == null;
        if (next != null && !enabled && nextEpisodeButton.hasFocus()) {
            restoreNextEpisodeFocus = true;
            restoreRestartFocus = true;
        }
        if (next == null && nextEpisodeButton.hasFocus()) {
            restoreNextEpisodeFocus = false;
            restoreRestartFocus = true;
        }
        nextEpisodeButton.setVisibility(next == null ? View.GONE : View.VISIBLE);
        nextEpisodeButton.setEnabled(enabled);
        nextEpisodeButton.setFocusable(next != null);
        if (next != null) {
            String label = next.episode.title.isEmpty() ? next.media.title : next.episode.title;
            nextEpisodeButton.setContentDescription("Play next episode: " + safeLabel(label));
        }
        if (restoreNextEpisodeFocus && next == null) {
            restoreNextEpisodeFocus = false;
            restoreRestartFocus = true;
        }
        updateEpisodeCatalogueButton();
        restorePendingNavigationFocus();
        updatePictureInPictureParams();
    }

    private void restorePendingNavigationFocus() {
        if (!television) return;
        if (!restoreNextEpisodeFocus && !restoreRestartFocus) return;

        boolean nextAvailable = nextEpisodeButton != null && nextEpisodeButton.isShown()
                && nextEpisodeButton.isEnabled() && nextEpisodeButton.isFocusable();
        if (restoreNextEpisodeFocus && nextAvailable
                && (nextEpisodeButton.hasFocus() || nextEpisodeButton.requestFocus())) {
            restoreNextEpisodeFocus = false;
            restoreRestartFocus = false;
            return;
        }

        if (restoreNextEpisodeFocus
                && (nextEpisodeButton == null || !nextEpisodeButton.isShown())) {
            restoreNextEpisodeFocus = false;
            restoreRestartFocus = true;
        }
        if (restoreNextEpisodeFocus && nextEpisodeButton != null
                && nextEpisodeButton.isShown() && !nextEpisodeButton.isEnabled()) {
            restoreRestartFocus = true;
        }

        // Keep Next pending while it is disabled, but move focus to Restart so the user can
        // cancel the lookup. If Next disappears or Restart is unavailable, fall back to Play.
        if (restoreRestartFocus && restartButton != null && restartButton.isShown()
                && restartButton.isEnabled()
                && (restartButton.hasFocus() || restartButton.requestFocus())) {
            restoreRestartFocus = false;
            return;
        }

        restoreRestartFocus = false;
        if (playPauseButton != null && playPauseButton.isShown()
                && playPauseButton.isEnabled() && playPauseButton.isFocusable()) {
            playPauseButton.requestFocus();
        }
    }

    private void cancelQueuedEpisodeResolution() {
        queuedEpisodeResolutionGeneration++;
        if (unifiedQueuedBatch != null) unifiedQueuedBatch.close();
        unifiedQueuedBatch = null;
        joinedUnifiedPreload = null;
        if (queuedEpisodeLinksBatch != null) queuedEpisodeLinksBatch.close();
        queuedEpisodeLinksBatch = null;
        queuedEpisodeResolution = null;
        removeQueuedSkipLinkButton();
        queuedEpisodeNaturalEndPending = false;
        updateNextEpisodeButton();
        if (promptButton != null) promptButton.setEnabled(true);
    }

    private String phoneTitleCaption() {
        String episode = episodeCaption();
        if (!episode.isEmpty()) return episode;
        String type = request.media.mediaType;
        if (!type.isEmpty()) type = type.substring(0, 1).toUpperCase(Locale.ROOT)
                + type.substring(1).toLowerCase(Locale.ROOT);
        return type + (request.media.year.isEmpty() ? "" : (type.isEmpty() ? "" : " · ") + request.media.year);
    }

    private String episodeCaption() {
        if (request.episode.id.isEmpty() && request.episode.title.isEmpty()
                && request.episode.season < 1 && request.episode.number < 1) return "";
        StringBuilder out = new StringBuilder();
        if (request.episode.season > 0) out.append('S').append(request.episode.season);
        if (request.episode.number > 0) {
            if (out.length() > 0) out.append(" · ");
            out.append('E').append(request.episode.number);
        }
        if (!request.episode.title.isEmpty()) {
            if (out.length() > 0) out.append(" — ");
            out.append(request.episode.title);
        }
        return out.toString();
    }

    private String sourceCaption(PlaybackRequest.Source source) {
        return safeLabel(source.label);
    }

    private String providerCaption(PlaybackRequest.Source source) {
        if (source == null) return "";
        return source.providerAttribution.isEmpty()
                ? sourceCaption(source) : safeLabel(source.providerAttribution);
    }

    private void updateTvSourceCaption() {
        if (bottomSourceView != null) bottomSourceView.setText(providerCaption(currentSource));
    }

    private String subtitleCaption(String subtitleId) {
        if (subtitleId == null || subtitleId.isEmpty()) return " · Subtitles off";
        if (subtitleId.startsWith("external:")) {
            String id = subtitleId.substring("external:".length());
            PlaybackRequest.Source source = dialogSource == null ? currentSource : dialogSource;
            List<TrackChoice> embedded = visibleEmbeddedSubtitleChoices(source);
            List<String> names = subtitleDisplayNames(source, embedded);
            for (int i = 0; i < source.subtitles.size(); i++) {
                PlaybackRequest.Subtitle subtitle = source.subtitles.get(i);
                if (subtitle.id.equals(id)) {
                    return " · " + names.get(i);
                }
            }
        }
        List<TrackChoice> embedded = visibleEmbeddedSubtitleChoices(currentSource);
        List<String> names = subtitleDisplayNames(currentSource, embedded);
        for (int i = 0; i < embedded.size(); i++) {
            if (embedded.get(i).choiceId.equals(subtitleId)) {
                return " · " + names.get(currentSource.subtitles.size() + i);
            }
        }
        return " · Subtitle selected";
    }

    private void updateSubtitleCaptionInfo() {
        if (infoView == null || currentSource == null) return;
        infoView.setText(getString(R.string.player_source_and_subtitle_caption,
                sourceCaption(currentSource),
                subtitleCaption(subtitlesEnabled ? selectedSubtitleId : "")));
    }

    private String audioDetail(Format format) {
        ArrayList<String> details = new ArrayList<>();
        if (!isEmpty(format.language) && !format.language.equalsIgnoreCase(format.label)) details.add(format.language);
        if (format.channelCount > 0) details.add(format.channelCount == 2 ? "Stereo" : format.channelCount + " channels");
        if (!isEmpty(format.sampleMimeType)) {
            String mime = format.sampleMimeType;
            int slash = mime.lastIndexOf('/');
            details.add(slash >= 0 && slash < mime.length() - 1
                    ? mime.substring(slash + 1).toUpperCase(Locale.ROOT) : mime);
        }
        return join(details, " · ");
    }

    private static String safeLabel(String value) {
        if (value == null || value.trim().isEmpty()) return "Source";
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!Character.isISOControl(ch)) clean.append(ch);
        }
        String label = clean.toString().trim();
        if (label.isEmpty()) return "Source";
        String lower = label.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("://") || lower.startsWith("www.")) return "Source";
        return label;
    }

    private static String join(List<String> values, String separator) {
        StringBuilder out = new StringBuilder();
        for (String value : values) if (value != null && !value.isEmpty()) {
            if (out.length() > 0) out.append(separator);
            out.append(value);
        }
        return out.toString();
    }

    private static String formatPhoneTime(long value) {
        String formatted = formatTime(value);
        return formatted.indexOf(':') == 1 ? "0" + formatted : formatted;
    }

    private static String formatTime(long value) {
        long totalSeconds = Math.max(0L, value / 1000L);
        long seconds = totalSeconds % 60L;
        long minutes = (totalSeconds / 60L) % 60L;
        long hours = totalSeconds / 3600L;
        if (hours > 0L) return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        return String.format(java.util.Locale.ROOT, "%d:%02d", totalSeconds / 60L, seconds);
    }

    private static boolean isEmpty(String value) { return value == null || value.isEmpty(); }

    private boolean isTelevisionDevice() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK;
        return mode == Configuration.UI_MODE_TYPE_TELEVISION;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView text(String value, float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String label, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(TEXT);
        button.setTextSize(television ? 14 : 12);
        button.setAllCaps(false);
        button.setMinHeight(dp(44));
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        button.setBackground(roundRect(SURFACE, dp(5)));
        button.setFocusable(true);
        button.setOnFocusChangeListener((view, focused) -> {
            view.setBackground(roundRect(focused ? SURFACE_HI : SURFACE, dp(5)));
            button.setTextColor(focused ? TEAL : TEXT);
        });
        button.setOnClickListener(action);
        return button;
    }

    private void styleTransportButton(TextView button, int diameter, boolean primary) {
        button.setTextSize(television ? (primary ? 25 : 18) : (primary ? 40 : 22));
        button.setMinWidth(dp(diameter));
        button.setMinHeight(dp(diameter));
        button.setMaxWidth(dp(diameter));
        button.setMaxHeight(dp(diameter));
        button.setPadding(0, 0, 0, 0);
        button.setGravity(Gravity.CENTER);
        button.setBackground(oval(primary ? 0xFFF2F3F0 : 0xCC171B1F));
        button.setTextColor(primary ? 0xFF101316 : TEXT);
        button.setOnFocusChangeListener((view, focused) -> {
            if (television && focused) {
                view.setBackground(oval(primary ? Color.WHITE : 0xFF343B40));
                button.setTextColor(primary ? 0xFF101316 : Color.WHITE);
                view.setScaleX(1.13f);
                view.setScaleY(1.13f);
            } else {
                view.setBackground(oval(primary ? 0xFFF2F3F0
                        : (focused ? SURFACE_HI : 0xCC171B1F)));
                button.setTextColor(primary ? 0xFF101316 : (focused ? TEAL : TEXT));
                view.setScaleX(1f);
                view.setScaleY(1f);
            }
        });
        if (!television && !primary) {
            PhonePlayerChrome.styleAction(button, true, 0);
        }
    }

    private void setSkipTransportLabel(Button button, String symbol, String contentDescription) {
        SpannableString label = new SpannableString(symbol + "\n10");
        int numberStart = symbol.length() + 1;
        label.setSpan(new RelativeSizeSpan(0.46f), numberStart, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new StyleSpan(Typeface.BOLD), numberStart, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(label);
        button.setContentDescription(contentDescription);
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    private GradientDrawable oval(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setShape(GradientDrawable.OVAL);
        return shape;
    }

    private LinearLayout.LayoutParams marginLayout(int horizontal, int vertical) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.leftMargin = dp(horizontal); params.rightMargin = dp(horizontal);
        params.topMargin = dp(vertical); params.bottomMargin = dp(vertical);
        return params;
    }

    private LinearLayout.LayoutParams marginParams(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.leftMargin = dp(left); params.topMargin = dp(top); params.rightMargin = dp(right); params.bottomMargin = dp(bottom);
        return params;
    }

    private static Map<String, Map<String, String>> subtitleHeadersByResource(
            PlaybackRequest.Source source) {
        if (source == null || source.subtitles.isEmpty()) return Collections.emptyMap();
        LinkedHashMap<String, Map<String, String>> headersByUri = new LinkedHashMap<>();
        Set<String> conflictingUris = new HashSet<>();
        for (PlaybackRequest.Subtitle subtitle : source.subtitles) {
            if (subtitle == null || subtitle.headers.isEmpty()) continue;
            Map<String, String> previous = headersByUri.putIfAbsent(subtitle.uri, subtitle.headers);
            if (previous != null && !previous.equals(subtitle.headers)) {
                conflictingUris.add(subtitle.uri);
            }
        }
        for (String uri : conflictingUris) headersByUri.remove(uri);
        return headersByUri.isEmpty() ? Collections.emptyMap()
                : Collections.unmodifiableMap(headersByUri);
    }

    private static Set<String> subtitleResourceUris(PlaybackRequest.Source source) {
        if (source == null || source.subtitles.isEmpty()) return Collections.emptySet();
        HashSet<String> uris = new HashSet<>();
        for (PlaybackRequest.Subtitle subtitle : source.subtitles) {
            if (subtitle != null) uris.add(subtitle.uri);
        }
        return uris.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(uris);
    }

    /**
     * Per-source HTTP factory that confines video headers to the video origin and subtitle headers
     * to their exact subtitle URI. Cross-origin redirects are accepted only over HTTPS and drop
     * source headers and provider interceptors before the new origin is contacted.
     */
    static final class OriginBoundHttpDataSourceFactory implements HttpDataSource.Factory {
        private final Origin sourceOrigin;
        private final boolean loopbackTorrentSource;
        private final Map<String, Map<String, String>> resourceHeadersByUri;
        private final Set<String> subtitleResourceUris;
        private final OkHttpClient httpClient;
        private final PlaybackRedirectPolicy.ProviderInterceptorGate providerInterceptorGate =
                new PlaybackRedirectPolicy.ProviderInterceptorGate();
        private final HttpDataSource.RequestProperties defaultHeaders =
                new HttpDataSource.RequestProperties();

        OriginBoundHttpDataSourceFactory(String sourceUri, Map<String, String> headers,
                                         Interceptor providerInterceptor) {
            this(sourceUri, headers, providerInterceptor,
                    Collections.emptyMap(), Collections.emptySet());
        }

        OriginBoundHttpDataSourceFactory(String sourceUri, Map<String, String> headers,
                                         Interceptor providerInterceptor,
                                         Map<String, Map<String, String>> resourceHeadersByUri,
                                         Set<String> subtitleResourceUris) {
            this(sourceUri, headers, providerInterceptor, resourceHeadersByUri,
                    subtitleResourceUris, null, null, null);
        }

        /** Test seam for local endpoints; production constructors retain pinned DNS and default TLS. */
        OriginBoundHttpDataSourceFactory(String sourceUri, Map<String, String> headers,
                                         Interceptor providerInterceptor,
                                         Map<String, Map<String, String>> resourceHeadersByUri,
                                         Set<String> subtitleResourceUris,
                                         Dns testDns, SSLSocketFactory testSslSocketFactory,
                                         X509TrustManager testTrustManager) {
            sourceOrigin = Origin.parse(sourceUri);
            this.resourceHeadersByUri = immutableResourceHeaders(resourceHeadersByUri);
            this.subtitleResourceUris = subtitleResourceUris == null || subtitleResourceUris.isEmpty()
                    ? Collections.emptySet() : Collections.unmodifiableSet(
                            new HashSet<>(subtitleResourceUris));
            loopbackTorrentSource = isLoopbackTorrentStreamUrl(sourceUri)
                    && isValidTorrentAuthHeaders(headers)
                    && OrbitTorrentEngine.isTrustedStreamRequest(sourceUri, headers);
            // The custom DNS changes only socket destinations; TLS keeps the request URL hostname.
            OkHttpClient.Builder clientBuilder = new OkHttpClient.Builder()
                    .dns(testDns == null ? PlaybackDnsPinning.newDns(loopbackTorrentSource) : testDns)
                    .proxy(Proxy.NO_PROXY)
                    .connectionPool(new ConnectionPool())
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(loopbackTorrentSource ? TORRENT_STREAM_READ_TIMEOUT_SECONDS : 8,
                            TimeUnit.SECONDS);
            if (testSslSocketFactory != null) {
                if (testTrustManager == null) {
                    throw new IllegalArgumentException("A test TLS socket factory requires its trust manager.");
                }
                clientBuilder.sslSocketFactory(testSslSocketFactory, testTrustManager);
            }
            if (providerInterceptor != null) {
                clientBuilder.addInterceptor(chain -> {
                    Request request = chain.request();
                    ProviderRequestPolicy policy = request.tag(ProviderRequestPolicy.class);
                    if (policy == null || !policy.allowsProviderInterceptor()) {
                        return chain.proceed(request);
                    }
                    return providerInterceptor.intercept(chain);
                });
            }
            clientBuilder.addNetworkInterceptor(chain -> {
                Request request = chain.request();
                ProviderRequestPolicy policy = request.tag(ProviderRequestPolicy.class);
                if (policy != null && policy.mustRejectBeforeNetwork()) {
                    throw new IOException(
                            "The provider interceptor was disabled before media could be sent.");
                }
                Origin requestOrigin = Origin.parse(request.url().toString());
                if (policy == null || !policy.origin.sameAs(requestOrigin)) {
                    throw new IOException("The provider interceptor changed the media request origin.");
                }
                if ("http".equals(requestOrigin.scheme) && !policy.loopbackTorrent
                        && (hasCleartextQuery(request.url().toString())
                                || hasUnexpectedCleartextHeader(request, policy))) {
                    throw new IOException(
                            "Orbit cannot use an HTTP link with a query string or provider headers.");
                }
                return chain.proceed(request);
            });
            httpClient = clientBuilder.build();
            setDefaultRequestProperties(headers);
        }

        @Override public HttpDataSource createDataSource() {
            return new OriginBoundHttpDataSource(sourceOrigin, defaultHeaders.getSnapshot(),
                    loopbackTorrentSource, resourceHeadersByUri, subtitleResourceUris, httpClient,
                    providerInterceptorGate);
        }

        private static Map<String, Map<String, String>> immutableResourceHeaders(
                Map<String, Map<String, String>> source) {
            if (source == null || source.isEmpty()) return Collections.emptyMap();
            LinkedHashMap<String, Map<String, String>> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, String>> entry : source.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) continue;
                copy.put(entry.getKey(), Collections.unmodifiableMap(
                        new LinkedHashMap<>(entry.getValue())));
            }
            return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
        }

        @Override public HttpDataSource.Factory setDefaultRequestProperties(Map<String, String> headers) {
            defaultHeaders.clearAndSet(headers == null ? Collections.emptyMap() : headers);
            return this;
        }
    }

    private static final class OriginBoundHttpDataSource extends BaseDataSource
            implements HttpDataSource {
        private static final int MAX_REDIRECTS = 8;
        private static final String ICY_METADATA_HEADER = "Icy-MetaData";
        private static final String ICY_METADATA_ENABLED = "1";

        private final Origin sourceOrigin;
        private final Map<String, String> defaultHeaders;
        private final boolean loopbackTorrentSource;
        private final Map<String, Map<String, String>> resourceHeadersByUri;
        private final Set<String> subtitleResourceUris;
        private final OkHttpClient httpClient;
        private final PlaybackRedirectPolicy.ProviderInterceptorGate providerInterceptorGate;
        private final HttpDataSource.RequestProperties requestProperties =
                new HttpDataSource.RequestProperties();
        private final Object requestLock = new Object();
        private DataSpec openedDataSpec;
        private Call call;
        private Response response;
        private volatile InputStream inputStream;
        private long requestGeneration;
        private boolean openCancelled;
        private Uri currentUri;
        private Map<String, List<String>> responseHeaders = Collections.emptyMap();
        private long bytesRemaining = C.LENGTH_UNSET;
        private int responseCode = -1;
        private boolean transferStarted;

        OriginBoundHttpDataSource(Origin sourceOrigin, Map<String, String> defaultHeaders,
                                  boolean loopbackTorrentSource,
                                  Map<String, Map<String, String>> resourceHeadersByUri,
                                  Set<String> subtitleResourceUris,
                                  OkHttpClient httpClient,
                                  PlaybackRedirectPolicy.ProviderInterceptorGate providerInterceptorGate) {
            super(true);
            this.sourceOrigin = sourceOrigin;
            this.defaultHeaders = defaultHeaders == null
                    ? Collections.emptyMap() : new LinkedHashMap<>(defaultHeaders);
            this.loopbackTorrentSource = loopbackTorrentSource;
            this.resourceHeadersByUri = resourceHeadersByUri == null
                    ? Collections.emptyMap() : resourceHeadersByUri;
            this.subtitleResourceUris = subtitleResourceUris == null
                    ? Collections.emptySet() : subtitleResourceUris;
            this.httpClient = httpClient;
            this.providerInterceptorGate = providerInterceptorGate;
        }

        private static HttpDataSourceException openFailure(String message, DataSpec dataSpec) {
            return new HttpDataSourceException(message, dataSpec,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN);
        }

        @Override public long open(DataSpec dataSpec) throws HttpDataSourceException {
            if (dataSpec == null) throw new IllegalArgumentException("Data specification is required.");
            openedDataSpec = dataSpec;
            final long generation;
            synchronized (requestLock) {
                openCancelled = false;
                generation = ++requestGeneration;
            }
            transferInitializing(dataSpec);
            URL requestUrl;
            Origin requestOrigin;
            try {
                requestUrl = new URL(dataSpec.uri.toString());
                requestOrigin = Origin.parse(requestUrl.toExternalForm());
            } catch (Exception invalidUri) {
                throw openFailure("Invalid media request.", dataSpec);
            }
            if (requestOrigin == null) {
                throw openFailure("Unsupported media request origin.", dataSpec);
            }
            boolean validTorrentRequestHeaders = loopbackTorrentSource
                    && isValidTorrentAuthHeaders(defaultHeaders)
                    && hasOnlyAllowedTorrentDataSpecHeaders(dataSpec)
                    && requestProperties.getSnapshot().isEmpty()
                    && OrbitTorrentEngine.isTrustedStreamRequest(
                            dataSpec.uri.toString(), defaultHeaders);
            boolean mayUseSourceHeaders = sourceOrigin != null && sourceOrigin.sameAs(requestOrigin);
            String requestUri = dataSpec.uri.toString();
            boolean isSubtitleResource = subtitleResourceUris.contains(requestUri);
            Map<String, String> resourceHeaders = resourceHeadersByUri.get(requestUri);
            boolean requestHasProviderHeaders = requestCarriesProviderHeaders(
                    dataSpec, mayUseSourceHeaders, resourceHeaders);
            boolean allowProviderInterceptor = providerInterceptorGate.allows(
                    mayUseSourceHeaders, isSubtitleResource);
            if ("http".equals(requestOrigin.scheme)
                    && ((!loopbackTorrentSource && requestHasProviderHeaders)
                            || (loopbackTorrentSource && !validTorrentRequestHeaders)
                            || (hasCleartextQuery(dataSpec.uri.toString())
                                    && !loopbackTorrentSource))) {
                throw openFailure(
                        "Orbit cannot use an HTTP link with a query string or provider headers.", dataSpec);
            }
            if (loopbackTorrentSource && (!isLoopbackTorrentStreamUrl(dataSpec.uri.toString())
                    || !OrbitTorrentEngine.isTrustedStreamRequest(
                            dataSpec.uri.toString(), defaultHeaders))) {
                throw openFailure("The local torrent stream request is invalid.", dataSpec);
            }
            String method = dataSpec.getHttpMethodString();
            if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                throw openFailure("Unsupported media request method.", dataSpec);
            }

            int redirects = 0;
            try {
                while (true) {
                    requestHasProviderHeaders = requestCarriesProviderHeaders(
                            dataSpec, mayUseSourceHeaders, resourceHeaders);
                    if ("http".equals(requestOrigin.scheme)
                            && ((!loopbackTorrentSource && requestHasProviderHeaders)
                                    || (loopbackTorrentSource && !validTorrentRequestHeaders)
                                    || (hasCleartextQuery(requestUrl.toExternalForm())
                                            && !loopbackTorrentSource))) {
                        throw openFailure(
                                "Orbit cannot use an HTTP link with a query string or provider headers.", dataSpec);
                    }
                    if (loopbackTorrentSource
                            && (!isLoopbackTorrentStreamUrl(requestUrl.toExternalForm())
                                    || !OrbitTorrentEngine.isTrustedStreamRequest(
                                            requestUrl.toExternalForm(), defaultHeaders))) {
                        throw openFailure("The local torrent stream request is invalid.", dataSpec);
                    }
                    Map<String, String> headers = requestHeaders(
                            dataSpec, mayUseSourceHeaders, resourceHeaders);
                    Request.Builder requestBuilder = new Request.Builder()
                            .url(requestUrl.toExternalForm())
                            .method(method, null)
                            .tag(ProviderRequestPolicy.class, new ProviderRequestPolicy(
                                    requestOrigin, loopbackTorrentSource && validTorrentRequestHeaders,
                                    allowProviderInterceptor, providerInterceptorGate,
                                    headers.keySet()));
                    for (Map.Entry<String, String> header : headers.entrySet()) {
                        requestBuilder.header(header.getKey(), header.getValue());
                    }
                    Call openedCall = httpClient.newCall(requestBuilder.build());
                    if (!publishCall(openedCall, generation)) {
                        throw new IOException("The media request was cancelled.");
                    }
                    Response openedResponse;
                    try {
                        openedResponse = openedCall.execute();
                    } catch (IOException failure) {
                        clearCall(openedCall);
                        throw failure;
                    }
                    if (!publishResponse(openedCall, openedResponse, generation)) {
                        openedResponse.close();
                        throw new IOException("The media request was cancelled.");
                    }
                    int code = openedResponse.code();
                    if (isRedirect(code)) {
                        String location = openedResponse.header("Location");
                        openedResponse.close();
                        if (!clearRedirectResponse(openedCall, openedResponse, generation)) {
                            throw new IOException("The media request was cancelled.");
                        }
                        if (location == null || location.trim().isEmpty()) {
                            throw openFailure("The media server returned an invalid redirect.", dataSpec);
                        }
                        URL redirected = new URL(requestUrl, location.trim());
                        Origin redirectedOrigin = Origin.parse(redirected.toExternalForm());
                        PlaybackRedirectPolicy.Decision redirectDecision =
                                PlaybackRedirectPolicy.decide(requestUrl.toExternalForm(),
                                        redirected.toExternalForm());
                        if (redirectedOrigin == null
                                || redirectDecision == PlaybackRedirectPolicy.Decision.REJECT) {
                            throw openFailure("The media redirect is not allowed.", dataSpec);
                        }
                        if (++redirects > MAX_REDIRECTS) {
                            throw openFailure("The media server returned too many redirects.", dataSpec);
                        }
                        if (redirectDecision
                                == PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS) {
                            mayUseSourceHeaders = false;
                            resourceHeaders = null;
                            providerInterceptorGate.onRedirect(redirectDecision);
                            allowProviderInterceptor = false;
                        }
                        requestUrl = redirected;
                        requestOrigin = redirectedOrigin;
                        continue;
                    }

                    responseCode = code;
                    responseHeaders = immutableHeaders(openedResponse.headers().toMultimap());
                    if (code < 200 || code >= 300) {
                        throw new InvalidResponseCodeException(code, "", null, responseHeaders,
                                dataSpec, new byte[0]);
                    }
                    // Reject declared error documents, not generic media or manifests.
                    if (!isSubtitleResource && com.auras.orbit.providers.ProviderMediaTypeMapper
                            .isExplicitNonMediaResponse(openedResponse.header("Content-Type"))) {
                        throw new HttpDataSourceException("The server returned a non-media document.",
                                dataSpec, PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                                HttpDataSourceException.TYPE_OPEN);
                    }
                    currentUri = Uri.parse(openedResponse.request().url().toString());
                    ResponseBody body = openedResponse.body();
                    InputStream responseStream = body == null
                            ? new ByteArrayInputStream(new byte[0]) : body.byteStream();
                    synchronized (requestLock) {
                        if (!isRequestCurrentLocked(openedCall, openedResponse, generation)) {
                            responseStream.close();
                            throw new IOException("The media request was cancelled.");
                        }
                        inputStream = responseStream;
                    }
                    long contentLength = contentLength(openedResponse);
                    long rangeLength = code == HttpURLConnection.HTTP_PARTIAL
                            ? contentRangeLength(openedResponse, dataSpec.position, dataSpec)
                            : C.LENGTH_UNSET;
                    if (rangeLength >= 0) contentLength = rangeLength;
                    if (code == HttpURLConnection.HTTP_OK && dataSpec.position > 0) {
                        skipFully(inputStream, dataSpec.position);
                        if (contentLength >= 0) contentLength = Math.max(0L, contentLength - dataSpec.position);
                    }
                    bytesRemaining = dataSpec.length == C.LENGTH_UNSET ? contentLength
                            : contentLength < 0 ? dataSpec.length : Math.min(dataSpec.length, contentLength);
                    synchronized (requestLock) {
                        if (!isRequestCurrentLocked(openedCall, openedResponse, generation)) {
                            throw new IOException("The media request was cancelled.");
                        }
                        transferStarted(dataSpec);
                        transferStarted = true;
                    }
                    return bytesRemaining;
                }
            } catch (HttpDataSourceException failure) {
                closeQuietly();
                throw failure;
            } catch (IOException failure) {
                closeQuietly();
                throw HttpDataSourceException.createForIOException(failure, dataSpec,
                        HttpDataSourceException.TYPE_OPEN);
            }
        }

        private boolean publishCall(Call candidate, long generation) {
            synchronized (requestLock) {
                if (openCancelled || generation != requestGeneration) return false;
                call = candidate;
                return true;
            }
        }

        private boolean publishResponse(Call candidate, Response candidateResponse, long generation) {
            synchronized (requestLock) {
                if (!isRequestCurrentLocked(candidate, null, generation)) return false;
                response = candidateResponse;
                return true;
            }
        }

        private boolean clearRedirectResponse(Call candidate, Response candidateResponse,
                long generation) {
            synchronized (requestLock) {
                if (response == candidateResponse) response = null;
                if (call == candidate) call = null;
                return !openCancelled && generation == requestGeneration;
            }
        }

        private void clearCall(Call candidate) {
            synchronized (requestLock) {
                if (call == candidate) call = null;
            }
        }

        private boolean isRequestCurrentLocked(Call candidate, Response candidateResponse,
                long generation) {
            return !openCancelled && generation == requestGeneration && call == candidate
                    && (candidateResponse == null || response == candidateResponse);
        }

        private Map<String, String> requestHeaders(DataSpec dataSpec, boolean mayUseSourceHeaders,
                Map<String, String> resourceHeaders) {
            LinkedHashMap<String, String> headers = new LinkedHashMap<>();
            if (mayUseSourceHeaders) {
                for (Map.Entry<String, String> entry : defaultHeaders.entrySet()) {
                    putHeader(headers, entry.getKey(), entry.getValue());
                }
                for (Map.Entry<String, String> entry : requestProperties.getSnapshot().entrySet()) {
                    putHeader(headers, entry.getKey(), entry.getValue());
                }
                if (dataSpec.httpRequestHeaders != null) {
                    for (Map.Entry<String, String> entry : dataSpec.httpRequestHeaders.entrySet()) {
                        putHeader(headers, entry.getKey(), entry.getValue());
                    }
                }
            }
            if (resourceHeaders != null) {
                for (Map.Entry<String, String> entry : resourceHeaders.entrySet()) {
                    putHeader(headers, entry.getKey(), entry.getValue());
                }
            }
            if (dataSpec.position != 0 || dataSpec.length != C.LENGTH_UNSET) {
                String range = "bytes=" + dataSpec.position + "-";
                if (dataSpec.length != C.LENGTH_UNSET) {
                    range += Long.toString(dataSpec.position + dataSpec.length - 1L);
                }
                putHeader(headers, "Range", range);
            }
            if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
                putHeaderIfAbsent(headers, "Accept-Encoding", "identity");
            }
            return headers;
        }

        private boolean requestCarriesProviderHeaders(DataSpec dataSpec,
                boolean mayUseSourceHeaders, Map<String, String> resourceHeaders) {
            if (mayUseSourceHeaders
                    && (!defaultHeaders.isEmpty() || !requestProperties.getSnapshot().isEmpty())) return true;
            if (resourceHeaders != null && !resourceHeaders.isEmpty()) return true;
            Map<String, String> dataSpecHeaders = dataSpec.httpRequestHeaders;
            if (dataSpecHeaders == null || dataSpecHeaders.isEmpty()) return false;
            if (dataSpecHeaders.size() != 1) return true;
            Map.Entry<String, String> header = dataSpecHeaders.entrySet().iterator().next();
            return header.getKey() == null
                    || !ICY_METADATA_HEADER.equalsIgnoreCase(header.getKey())
                    || !ICY_METADATA_ENABLED.equals(header.getValue());
        }

        /** Media3 adds this harmless default header even to the authenticated loopback stream. */
        private boolean hasOnlyAllowedTorrentDataSpecHeaders(DataSpec dataSpec) {
            Map<String, String> headers = dataSpec.httpRequestHeaders;
            if (headers == null || headers.isEmpty()) return true;
            if (headers.size() != 1) return false;
            Map.Entry<String, String> header = headers.entrySet().iterator().next();
            return header.getKey() != null
                    && ICY_METADATA_HEADER.equalsIgnoreCase(header.getKey())
                    && ICY_METADATA_ENABLED.equals(header.getValue());
        }

        private static void putHeader(Map<String, String> headers, String name, String value) {
            String existing = null;
            for (String key : headers.keySet()) {
                if (key.equalsIgnoreCase(name)) { existing = key; break; }
            }
            if (existing != null) headers.remove(existing);
            headers.put(name, value);
        }

        private static void putHeaderIfAbsent(Map<String, String> headers, String name, String value) {
            for (String key : headers.keySet()) if (key.equalsIgnoreCase(name)) return;
            headers.put(name, value);
        }

        private static boolean isRedirect(int code) {
            return code == HttpURLConnection.HTTP_MULT_CHOICE
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308;
        }

        private static Map<String, List<String>> immutableHeaders(Map<String, List<String>> input) {
            if (input == null || input.isEmpty()) return Collections.emptyMap();
            return Collections.unmodifiableMap(new LinkedHashMap<>(input));
        }

        private static long contentLength(Response response) {
            String value = response.header("Content-Length");
            if (value == null) return C.LENGTH_UNSET;
            try { return Math.max(0L, Long.parseLong(value.trim())); }
            catch (NumberFormatException ignored) { return C.LENGTH_UNSET; }
        }

        private static long contentRangeLength(Response response, long requestedPosition,
                DataSpec dataSpec) throws HttpDataSourceException {
            String value = response.header("Content-Range");
            if (value == null) return C.LENGTH_UNSET;
            String range = value.trim();
            int space = range.indexOf(' ');
            int dash = range.indexOf('-', space + 1);
            int slash = range.indexOf('/', dash + 1);
            if (space < 0 || dash < 0 || slash < 0) return C.LENGTH_UNSET;
            try {
                long start = Long.parseLong(range.substring(space + 1, dash).trim());
                long end = Long.parseLong(range.substring(dash + 1, slash).trim());
                if (start != requestedPosition || end < start) {
                    throw openFailure("The media server returned an invalid byte range.", dataSpec);
                }
                return end - start + 1L;
            } catch (NumberFormatException ignored) {
                return C.LENGTH_UNSET;
            }
        }

        private static void skipFully(InputStream stream, long bytes) throws IOException {
            OriginBoundStreamProgress.skipFully(stream, bytes);
        }

        @Override public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException {
            if (length == 0) return 0;
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT;
            try {
                int requested = bytesRemaining == C.LENGTH_UNSET ? length
                        : (int) Math.min((long) length, bytesRemaining);
                int read = OriginBoundStreamProgress.read(inputStream, buffer, offset, requested);
                if (read == -1) {
                    if (bytesRemaining != C.LENGTH_UNSET) {
                        throw new EOFException("The media stream ended before the declared length.");
                    }
                    return C.RESULT_END_OF_INPUT;
                }
                if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= read;
                bytesTransferred(read);
                return read;
            } catch (IOException failure) {
                throw HttpDataSourceException.createForIOException(failure, openedDataSpec,
                        HttpDataSourceException.TYPE_READ);
            }
        }

        @Override public Uri getUri() { return currentUri; }

        @Override public Map<String, List<String>> getResponseHeaders() { return responseHeaders; }

        @Override public int getResponseCode() { return responseCode; }

        @Override public void setRequestProperty(String name, String value) {
            requestProperties.set(name, value);
        }

        @Override public void clearRequestProperty(String name) { requestProperties.remove(name); }

        @Override public void clearAllRequestProperties() { requestProperties.clear(); }

        @Override public void close() throws HttpDataSourceException {
            try {
                if (inputStream != null) inputStream.close();
            } catch (IOException failure) {
                throw HttpDataSourceException.createForIOException(failure, openedDataSpec,
                        HttpDataSourceException.TYPE_CLOSE);
            } finally {
                disconnect();
                if (transferStarted) {
                    transferStarted = false;
                    super.transferEnded();
                }
                bytesRemaining = C.LENGTH_UNSET;
                currentUri = null;
                responseHeaders = Collections.emptyMap();
                responseCode = -1;
            }
        }

        private void closeQuietly() {
            try { if (inputStream != null) inputStream.close(); }
            catch (IOException ignored) { }
            disconnect();
            if (transferStarted) {
                transferStarted = false;
                super.transferEnded();
            }
            bytesRemaining = C.LENGTH_UNSET;
            currentUri = null;
            responseHeaders = Collections.emptyMap();
            responseCode = -1;
        }

        private void disconnect() {
            Call activeCall;
            Response activeResponse;
            synchronized (requestLock) {
                openCancelled = true;
                requestGeneration++;
                activeCall = call;
                call = null;
                activeResponse = response;
                response = null;
                inputStream = null;
            }
            if (activeCall != null) activeCall.cancel();
            if (activeResponse != null) {
                try { activeResponse.close(); }
                catch (Exception ignored) { }
            }
        }
    }

    private static final class Origin {
        final String scheme;
        final String host;
        final int port;

        Origin(String scheme, String host, int port) {
            this.scheme = scheme;
            this.host = host;
            this.port = port;
        }

        static Origin parse(String rawUrl) {
            if (rawUrl == null || rawUrl.isEmpty()) return null;
            try {
                URI uri = new URI(rawUrl);
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if (scheme == null || host == null || host.isEmpty() || uri.getUserInfo() != null) return null;
                scheme = scheme.toLowerCase(Locale.ROOT);
                if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
                int port = uri.getPort();
                if (port < 0) port = "https".equals(scheme) ? 443 : 80;
                if (port < 1 || port > 65535) return null;
                return new Origin(scheme, host.toLowerCase(Locale.ROOT), port);
            } catch (URISyntaxException ignored) {
                return null;
            }
        }

        boolean sameAs(Origin other) {
            return other != null && scheme.equals(other.scheme)
                    && host.equals(other.host) && port == other.port;
        }
    }

    /** Request-local origin and header policy carried through provider interceptors. */
    private static final class ProviderRequestPolicy {
        final Origin origin;
        final boolean loopbackTorrent;
        final boolean allowProviderInterceptor;
        final PlaybackRedirectPolicy.ProviderInterceptorGate providerInterceptorGate;
        final Set<String> originalHeaderNames;
        private boolean providerInterceptorAdmitted;

        ProviderRequestPolicy(Origin origin, boolean loopbackTorrent,
                boolean allowProviderInterceptor,
                PlaybackRedirectPolicy.ProviderInterceptorGate providerInterceptorGate,
                Set<String> originalHeaders) {
            this.origin = origin;
            this.loopbackTorrent = loopbackTorrent;
            this.allowProviderInterceptor = allowProviderInterceptor;
            this.providerInterceptorGate = providerInterceptorGate;
            HashSet<String> normalized = new HashSet<>();
            if (originalHeaders != null) {
                for (String name : originalHeaders) {
                    if (name != null) normalized.add(name.toLowerCase(Locale.ROOT));
                }
            }
            this.originalHeaderNames = Collections.unmodifiableSet(normalized);
        }

        boolean allowsProviderInterceptor() {
            boolean admitted = providerInterceptorGate.admitsProviderInterceptor(
                    allowProviderInterceptor);
            if (admitted) providerInterceptorAdmitted = true;
            return admitted;
        }

        boolean mustRejectBeforeNetwork() {
            return providerInterceptorGate.mustRejectBeforeNetwork(providerInterceptorAdmitted);
        }
    }

    private static boolean hasUnexpectedCleartextHeader(Request request,
                                                         ProviderRequestPolicy policy) {
        for (String name : request.headers().names()) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (policy.originalHeaderNames.contains(lower)) continue;
            if ("host".equals(lower) || "connection".equals(lower)
                    || "accept-encoding".equals(lower) || "user-agent".equals(lower)) continue;
            return true;
        }
        return false;
    }

    private static boolean hasCleartextQuery(String rawUrl) {
        try {
            URI uri = new URI(rawUrl);
            return "http".equalsIgnoreCase(uri.getScheme()) && uri.getRawQuery() != null;
        } catch (URISyntaxException ignored) {
            return false;
        }
    }

    /** Accepts only TorrServer's loopback stream URL shape; no remote HTTP URL receives this exception. */
    private static boolean isLoopbackTorrentStreamUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.length() > 8192) return false;
        final URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException ignored) {
            return false;
        }
        if (!"http".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || !"127.0.0.1".equals(uri.getHost())
                || uri.getPort() < 1024 || uri.getPort() > 65535
                || uri.getUserInfo() != null || uri.getRawFragment() != null
                || uri.getRawQuery() == null) return false;

        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/stream/") || rawPath.length() <= 8
                || rawPath.length() > 4096 || rawPath.indexOf('\\') >= 0) return false;
        final String decodedPath;
        try {
            decodedPath = URLDecoder.decode(rawPath.substring("/stream/".length()), "UTF-8");
        } catch (IllegalArgumentException | java.io.UnsupportedEncodingException ignored) {
            return false;
        }
        if (decodedPath.isEmpty() || decodedPath.startsWith("/") || decodedPath.indexOf('\\') >= 0
                || decodedPath.indexOf('\u0000') >= 0) return false;
        for (String segment : decodedPath.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return false;
        }

        String[] parameters = uri.getRawQuery().split("&", -1);
        if (parameters.length != 3) return false;
        boolean link = false;
        boolean index = false;
        boolean play = false;
        for (String parameter : parameters) {
            int equals = parameter.indexOf('=');
            if (equals < 0) {
                if ("play".equals(parameter)) play = true;
                else return false;
                continue;
            }
            if (equals == 0 || equals == parameter.length() - 1) return false;
            String key = parameter.substring(0, equals);
            String value = parameter.substring(equals + 1);
            if ("link".equals(key)) {
                if (!value.matches("(?i)[0-9a-f]{40}")) return false;
                link = true;
            } else if ("index".equals(key)) {
                if (!value.matches("[0-9]{1,7}")) return false;
                try {
                    if (Integer.parseInt(value) > 1_000_000) return false;
                } catch (NumberFormatException ignored) {
                    return false;
                }
                index = true;
            } else return false;
        }
        return link && index && play;
    }

    private static boolean isValidTorrentAuthHeaders(Map<String, String> headers) {
        if (headers == null || headers.size() != 2) return false;
        String serverToken = null;
        String sessionCapability = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) return false;
            if (TORRENT_AUTH_HEADER.equalsIgnoreCase(entry.getKey())) {
                serverToken = entry.getValue();
            } else if (OrbitTorrentEngine.SESSION_AUTH_HEADER.equalsIgnoreCase(entry.getKey())) {
                sessionCapability = entry.getValue();
            } else {
                return false;
            }
        }
        return serverToken != null && serverToken.matches("(?i)[0-9a-f]{64}")
                && sessionCapability != null && sessionCapability.matches("(?i)[0-9a-f]{64}");
    }

    private final class TrackChoice {
        final String choiceId, name, detail;
        final Tracks.Group group;
        final int trackIndex;
        final boolean selected;
        TrackChoice(String choiceId, String name, String detail, Tracks.Group group, int trackIndex, boolean selected) {
            this.choiceId = choiceId; this.name = name; this.detail = detail;
            this.group = group; this.trackIndex = trackIndex; this.selected = selected;
        }
    }

    private final class BoundedTrackScrollView extends ScrollView {
        private final int maxHeight;

        BoundedTrackScrollView(Context context, int maxHeight) {
            super(context);
            this.maxHeight = Math.max(1, maxHeight);
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
            int limit = availableHeight == 0 ? maxHeight : Math.min(maxHeight, availableHeight);
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (tvLinkDiscoveryView != null || youtubeTrailerWebView != null) return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            boolean isTransportControlFocused = television && controlsVisible
                    && ((playPauseButton != null && playPauseButton.hasFocus())
                            || (seekBar != null && seekBar.hasFocus()));
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                if (event.getRepeatCount() == 0) togglePlayPause();
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_REWIND) { seekBy(-10_000L); return true; }
            if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) { seekBy(10_000L); return true; }
            if (!controlsVisible && code == KeyEvent.KEYCODE_DPAD_LEFT) { seekBy(-10_000L); return true; }
            if (!controlsVisible && code == KeyEvent.KEYCODE_DPAD_RIGHT) { seekBy(10_000L); return true; }
            if (isTransportControlFocused
                    && (code == KeyEvent.KEYCODE_DPAD_LEFT
                            || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                seekBy(code == KeyEvent.KEYCODE_DPAD_LEFT ? -10_000L : 10_000L);
                return true;
            }
            if (isTransportControlFocused
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
                if (event.getRepeatCount() == 0) togglePlayPause();
                return true;
            }
            if (!controlsVisible && television
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
                // A visible prompt is outside the transport overlay. Its focused
                // button owns activation even when the transport has auto-hidden.
                if (promptButton != null && promptButton.isShown()
                        && promptButton.isEnabled() && promptButton.hasFocus()) {
                    return super.dispatchKeyEvent(event);
                }
                if (event.getRepeatCount() == 0) togglePlayPause();
                return true;
            }
            if (!controlsVisible && television
                    && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
                setControlsVisible(true); return true;
            }
            if (!controlsVisible && !television
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
                setControlsVisible(true); return true;
            }
            if (controlsVisible && (code == KeyEvent.KEYCODE_DPAD_LEFT
                    || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER)) {
                scheduleControlsHide();
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // API 33+ registers a predictive-back callback; this override is the pre-33 fallback.
    @Override @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation") public void onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) handleBackNavigation();
    }

    @Override public void onPictureInPictureModeChanged(boolean inPictureInPictureMode,
            Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig);
        pictureInPictureMode = inPictureInPictureMode;
        if (inPictureInPictureMode) {
            main.removeCallbacks(timelineRefreshTask);
            if (seeking) finishSeekPreviewScrub();
            setControlsVisible(false);
        } else if (activityResumed) {
            setControlsVisible(true);
        }
        updatePictureInPictureParams();
    }

    @Override public void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || television
                || !isAutomaticPictureInPictureEnabled(this)
                || player == null || !player.isPlaying()
                || !isPipAvailableForThisPlayer()) return;
        enterPictureInPictureFromControl();
    }

    @Override protected void onPause() {
        super.onPause();
        activityResumed = false;
        lifecyclePaused = true;
        cancelNextLinkPreload();
        if (youtubeTrailerWebView != null) youtubeTrailerWebView.onPause();
        main.removeCallbacks(timelineRefreshTask);
        boolean inPictureInPicture = isActuallyInPictureInPicture() || pictureInPictureMode;
        if (!inPictureInPicture && player != null) {
            wasPlayingBeforePause = player.getPlayWhenReady();
            player.pause();
        } else if (inPictureInPicture) {
            wasPlayingBeforePause = false;
        }
        if (!inPictureInPicture && seeking) finishSeekPreviewScrub();
        if (!currentEpisodeCompletionRecorded) {
            saveProgress();
            sendObserverProgress();
        }
        updateTimeAndPrompts();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!isActuallyInPictureInPicture() && !pictureInPictureMode && player != null) {
            if (player.getPlayWhenReady()) wasPlayingBeforePause = true;
            player.pause();
            if (!currentEpisodeCompletionRecorded) saveProgress();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (television && getApplication() instanceof com.auras.orbit.OrbitApplication) {
            ((com.auras.orbit.OrbitApplication) getApplication()).trimTvBrowsingArtworkForPlayback();
        }
        activityResumed = true;
        lifecyclePaused = false;
        resumeDeferredTrailerCompletion();
        if (youtubeTrailerWebView != null) youtubeTrailerWebView.onResume();
        hideSystemChrome();
        if (player != null && wasPlayingBeforePause) {
            wasPlayingBeforePause = false;
            player.play();
        }
        if (playerView != null && !isActuallyInPictureInPicture()) setControlsVisible(true);
        updatePictureInPictureParams();
        if (liveRetryReady) runPendingLiveNetworkRetry(liveRetryGeneration);
        updateTimeAndPrompts();
        scheduleTimelineRefresh();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cancelNextLinkPreload();
            if (providerOperationCoordinator != null) providerOperationCoordinator.playbackLinkCache().clear();
        }
    }

    @Override protected void onDestroy() {
        TorrentMetainfoFetcher.Cancellation torrentFetch = activeProviderTorrentFetch;
        activeProviderTorrentFetch = null;
        if (torrentFetch != null) torrentFetch.cancel();
        cancelContinueResumeWork();
        clearTvLinkDiscovery();
        if (unifiedInitialBatch != null) unifiedInitialBatch.close();
        unifiedInitialBatch = null;
        if (unifiedQueuedBatch != null) unifiedQueuedBatch.close();
        unifiedQueuedBatch = null;
        joinedUnifiedPreload = null;
        cancelNextLinkPreload();
        cancelRecoveryLinks();
        cancelDeferredProviderResolutionTrace();
        finishFirstRenderedFrameTrace();
        finishFirstStreamLoadTrace(OrbitStartupDiagnostics.InstantStage
                .PLAYER_FIRST_STREAM_LOAD_CANCELLED);
        dismissSourcesDialog();
        unregisterApi33BackCallback();
        cancelMediaLogoLoad();
        destroyYouTubeTrailerWebView();
        episodeArtworkGeneration++;
        cancelEpisodeDrawerThumbnailLoads();
        episodeDrawerTmdbArtwork.clear();
        episodeDrawerTmdbArtworkCheckedSeasons.clear();
        cancelDeferredTrailerResolution();
        resetSeekPreviewForSource();
        synchronized (PIP_ACTIVITY_LOCK) {
            if (activePipActivity.get() == this) activePipActivity = new WeakReference<>(null);
        }
        main.removeCallbacks(hideControlsTask);
        main.removeCallbacks(timelineRefreshTask);
        main.removeCallbacks(progressTask);
        providerResolutionGeneration++;
        cancelQueuedEpisodeResolution();
        cancelLiveNetworkRetry();
        skipSegmentLookupGeneration++;
        if (skipSegmentLookupTask != null) skipSegmentLookupTask.cancel(true);
        skipSegmentLookupTask = null;
        if (providerLinksBatch != null) providerLinksBatch.close();
        providerLinksBatch = null;
        deferredProviderPlayback = null;
        if (!currentEpisodeCompletionRecorded) saveProgress();
        if (isFinishing() && !activityStopNotified && request != null) {
            if (!currentEpisodeCompletionRecorded) {
                notifyObserverStopped(continuationCompletionPersisted ? StopReason.COMPLETED
                        : lastSourceFailed ? StopReason.FAILURE : StopReason.USER_EXIT);
            }
            activityStopNotified = true;
            unregisterPlaybackObserver(request.observerKey);
        }
        if (isFinishing()) releaseUnreferencedSubtitleDocumentGrants();
        if (isFinishing()) releaseTorrentPlaybackSession();
        if (request != null) request.closeProviderHooks();
        activeVerifierHooks = null;
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
        super.onDestroy();
    }

    private void releaseUnreferencedSubtitleDocumentGrants() {
        LinkedHashSet<String> referenced = new LinkedHashSet<>();
        if (request != null && request.sources != null) {
            for (PlaybackRequest.Source source : request.sources) {
                if (source == null || source.subtitles == null) continue;
                for (PlaybackRequest.Subtitle subtitle : source.subtitles) {
                    if (subtitle == null || TextUtils.isEmpty(subtitle.uri)) continue;
                    Uri uri = Uri.parse(subtitle.uri);
                    if ("content".equalsIgnoreCase(uri.getScheme())) referenced.add(uri.toString());
                }
            }
        }
        SubtitleDocumentGrantManager.releaseUnreferenced(this, referenced);
    }
}

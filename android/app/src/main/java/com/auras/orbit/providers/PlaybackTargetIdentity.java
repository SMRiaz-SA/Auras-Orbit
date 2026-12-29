package com.auras.orbit.providers;

import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.TmdbTitleMetadataRepository;
import java.io.IOException;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/** Shared immutable content evidence. No provider-local URL, token, headers or payload. */
public final class PlaybackTargetIdentity {
    public final String originalProviderId, originalStableId, title, year, synopsis;
    public final MediaKind kind;
    public final String claimedImdbId, verifiedImdbId;
    public final int verifiedTmdbId;
    public final List<String> verifiedTitles;
    public final boolean verifiedCanonicalEpisode;
    public final String canonicalStremioVideoId;
    public final String episodeId, episodeTitle, variant;
    public final int actualSeason, episodeNumber;
    public final long episodeAirDateMs;

    private PlaybackTargetIdentity(String originalProviderId, String originalStableId,
            String title, String year, String synopsis, MediaKind kind, String claimedImdbId,
            String verifiedImdbId, int verifiedTmdbId, String episodeId, String episodeTitle,
            int actualSeason, int episodeNumber, String variant, long episodeAirDateMs,
            boolean verifiedCanonicalEpisode,String canonicalStremioVideoId, List<String> verifiedTitles) {
        if (kind != MediaKind.MOVIE && kind != MediaKind.SERIES)
            throw new IllegalArgumentException("Movie or series required");
        this.originalProviderId = required(originalProviderId, 256);
        this.originalStableId = required(originalStableId, 4096);
        this.title = required(title, 512);
        this.year = premiereYear(year,kind);
        this.synopsis = synopsis == null || synopsis.trim().length() > 4096 ? "" : synopsis.trim();
        this.kind = kind;
        this.claimedImdbId = validImdb(claimedImdbId) ? claimedImdbId : "";
        this.verifiedImdbId = validImdb(verifiedImdbId) ? verifiedImdbId : "";
        this.verifiedTmdbId = Math.max(0, verifiedTmdbId);
        this.verifiedTitles = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(verifiedTitles));
        this.verifiedCanonicalEpisode = verifiedCanonicalEpisode;
        String expected=claimedImdbId+":"+actualSeason+":"+episodeNumber;
        this.canonicalStremioVideoId=canonicalStremioVideoId!=null
                &&canonicalStremioVideoId.equals(expected)&&validImdb(claimedImdbId)
                &&actualSeason>0&&episodeNumber>0?canonicalStremioVideoId:"";
        this.episodeId = bounded(episodeId, 4096);
        this.episodeTitle = bounded(episodeTitle, 512);
        this.actualSeason = actualSeason;
        this.episodeNumber = episodeNumber;
        this.variant = bounded(variant, 32);
        this.episodeAirDateMs = Math.max(0L, episodeAirDateMs);
        if (kind == MediaKind.SERIES && this.episodeId.isEmpty())
            throw new IllegalArgumentException("Exact original episode required");
    }

    public static PlaybackTargetIdentity fromDetails(String providerId, MediaItem details,
            MediaItem.EpisodeItem episode) {
        if (details == null || (details.kind == MediaKind.SERIES) != (episode != null))
            throw new IllegalArgumentException("Exact playback target required");
        if (episode != null && !details.episodes.contains(episode))
            throw new IllegalArgumentException("Episode must belong to original details");
        return new PlaybackTargetIdentity(providerId, details.stableId, details.title, details.year,
                details.overview, details.kind, details.imdbId, "", 0,
                episode == null ? "" : episode.stableId, episode == null ? "" : episode.title,
                episode == null ? -1 : episode.season, episode == null ? -1 : episode.number,
                episode == null ? "" : episode.variant,
                episode == null ? 0L : episode.airDateEpochMillis,false,
                uniqueCanonicalId(details,episode), java.util.Collections.emptyList());
    }

    private static String uniqueCanonicalId(MediaItem details,MediaItem.EpisodeItem selected) {
        if(selected==null||selected.canonicalStremioVideoId.isEmpty()||!selected.variant.isEmpty())return "";
        int matches=0;
        for(MediaItem.EpisodeItem episode:details.episodes) {
            if(episode.season==selected.season&&episode.number==selected.number&&++matches>1)return "";
        }
        return matches==1?selected.canonicalStremioVideoId:"";
    }

    /** A valid provider ID claim is verified by one exact, typed TMDB mapping. Provider display
     * titles and dates are retained as aliases/evidence, but can vary across plugins and locales. */
    public PlaybackTargetIdentity verifyImdb(TmdbTitleMetadataRepository repository) throws IOException {
        if (repository == null || claimedImdbId.isEmpty()) return this;
        PlaybackTargetIdentity verified=verifyRecord(repository.loadFromImdbId(claimedImdbId, kind.name()));
        if(verified.kind==MediaKind.SERIES && verified.verifiedTmdbId>0
                && verified.actualSeason>0 && verified.episodeNumber>0 && verified.variant.isEmpty()){
            try{
                com.auras.orbit.metadata.TmdbEpisodeArtworkRepository.EpisodeEvidence evidence=
                    new com.auras.orbit.metadata.TmdbEpisodeArtworkRepository().loadEvidence(
                        verified.verifiedTmdbId,verified.actualSeason,verified.episodeNumber);
                if(evidence!=null)verified=verified.verifyEpisodeEvidence(evidence.getTitle(),evidence.getAirDateMs());
            }catch(java.util.concurrent.CancellationException cancelled){ throw cancelled; }
            catch(IOException|RuntimeException unavailable){
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                /* Keep title proof, not episode proof. */
            }
        }
        return verified;
    }

    // Package-private deterministic test seam for the lookup response contract.
    PlaybackTargetIdentity verifyRecord(TitleCatalogRecord record) {
        if (claimedImdbId.isEmpty() || record == null || !kind.name().equals(record.kind)
                || record.catalogId <= 0) return this;
        List<String> titles = new java.util.ArrayList<>();
        for (String value : java.util.Arrays.asList(title, record.title, record.originalTitle)) {
            if (value.isEmpty() || value.length() > 512) continue;
            String normalized = normalize(value);
            boolean duplicate = false;
            for (String existing : titles) {
                if (normalize(existing).equals(normalized)) { duplicate = true; break; }
            }
            if (!duplicate) titles.add(value);
        }
        return new PlaybackTargetIdentity(originalProviderId, originalStableId, title, year,
                synopsis, kind, claimedImdbId, claimedImdbId, record.catalogId,
                episodeId, episodeTitle, actualSeason, episodeNumber, variant, episodeAirDateMs,false,
                canonicalStremioVideoId, titles);
    }

    /** Require issuer-backed exact coordinates and meaningful independent corroboration. */
    PlaybackTargetIdentity verifyEpisodeEvidence(String issuerTitle,long issuerAirDate){
        if(kind!=MediaKind.SERIES || verifiedTmdbId<=0 || verifiedImdbId.isEmpty()
                || actualSeason<=0 || episodeNumber<=0 || !variant.isEmpty())return this;
        String name=normalize(episodeTitle), issuer=normalize(issuerTitle);
        boolean meaningful=!genericEpisodeTitle(name);
        boolean dates=episodeAirDateMs>0 && issuerAirDate>0;
        boolean dateMatches=dates && episodeAirDateMs/86_400_000L==issuerAirDate/86_400_000L;
        if((dates&&!dateMatches) || (meaningful&&!name.equals(issuer)) || (!meaningful&&!dateMatches))return this;
        return new PlaybackTargetIdentity(originalProviderId,originalStableId,title,year,synopsis,kind,
                claimedImdbId,verifiedImdbId,verifiedTmdbId,episodeId,episodeTitle,actualSeason,
                episodeNumber,variant,episodeAirDateMs,true,canonicalStremioVideoId,verifiedTitles);
    }

    /** Exact immutable evidence key; includes every corroborating field, never a playback payload. */
    java.util.List<Object> referenceKey(){
        return java.util.Arrays.asList(originalProviderId,originalStableId,title,year,synopsis,kind,
                claimedImdbId,verifiedImdbId,verifiedTmdbId,episodeId,episodeTitle,actualSeason,
                episodeNumber,variant,episodeAirDateMs,verifiedCanonicalEpisode,canonicalStremioVideoId,verifiedTitles);
    }

    /** Reject known contradictions. A verified canonical ID takes precedence over display text. */
    public boolean matchesDetails(MediaItem candidate) {
        if (candidate == null || candidate.kind != kind) return false;
        if (!claimedImdbId.isEmpty() && !candidate.imdbId.isEmpty()
                && !claimedImdbId.equals(candidate.imdbId)) return false;
        if (!verifiedImdbId.isEmpty() && verifiedImdbId.equals(candidate.imdbId)) return true;
        if (!sameTitleYear(candidate.title, candidate.year)) return false;
        String normalized = normalize(synopsis);
        return normalized.length() >= 80 && normalized.equals(normalize(candidate.overview));
    }

    /** Never pick the first plausible hit. */
    public MediaItem uniqueMatch(List<MediaItem> candidates) {
        if (candidates == null) return null;
        MediaItem found = null;
        for (MediaItem candidate : candidates) {
            if (!matchesDetails(candidate)) continue;
            if (found != null && found != candidate) return null;
            found = candidate;
        }
        return found;
    }

    /** Fixed diagnostic labels only. Matching remains governed by matchesDetails. */
    String rejectionReason(List<MediaItem> candidates) {
        if (candidates == null || candidates.isEmpty()) return "No matching title";
        int matches = 0;
        String reason = null;
        for (MediaItem candidate : candidates) {
            if (matchesDetails(candidate)) {
                matches++;
                continue;
            }
            String current;
            if (candidate == null || candidate.kind != kind) {
                current = "Title or type mismatch";
            } else if (!claimedImdbId.isEmpty() && !candidate.imdbId.isEmpty()
                    && !claimedImdbId.equals(candidate.imdbId)) {
                current = "IMDb identity mismatch";
            } else if (!verifiedImdbId.isEmpty()
                    && verifiedImdbId.equals(candidate.imdbId)) {
                current = "Identity could not be verified";
            } else if (!matchesKnownTitle(candidate.title)) {
                current = "Title or type mismatch";
            } else if (year.isEmpty() || premiereYear(candidate.year, kind).isEmpty()) {
                current = "Missing release year";
            } else if (!sameTitleYear(candidate.title, candidate.year)) {
                current = "Release year mismatch";
            } else {
                current = "Insufficient identity evidence";
            }
            if (reason == null) reason = current;
            else if (!reason.equals(current)) reason = "Identity could not be verified";
        }
        return matches > 1 ? "Ambiguous identity"
                : reason == null ? "Identity could not be verified" : reason;
    }

    /** Return only the alternative's own payload; reject unverified episode variants/order. */
    public String matchingPayload(MediaItem candidate) {
        if (!matchesDetails(candidate)) return "";
        if (kind == MediaKind.MOVIE) return candidate.providerData;
        MediaItem.EpisodeItem found=matchingEpisode(candidate);
        return found==null?"":found.providerData;
    }

    /** TMDB coordinates alone are not a proof of an IMDb/Stremio video namespace. */
    PlaybackTargetIdentity withCanonicalDetails(MediaItem candidate){
        if(!verifiedCanonicalEpisode||!matchesDetails(candidate)
                ||!verifiedImdbId.equals(candidate.imdbId))return this;
        MediaItem.EpisodeItem match=matchingEpisode(candidate);
        if(match==null||uniqueCanonicalId(candidate,match).isEmpty())return this;
        return new PlaybackTargetIdentity(originalProviderId,originalStableId,title,year,synopsis,kind,
                claimedImdbId,verifiedImdbId,verifiedTmdbId,episodeId,episodeTitle,actualSeason,
                episodeNumber,variant,episodeAirDateMs,true,match.canonicalStremioVideoId,verifiedTitles);
    }

    private MediaItem.EpisodeItem matchingEpisode(MediaItem candidate){
        if(candidate==null||actualSeason<=0||episodeNumber<=0)return null;
        MediaItem.EpisodeItem found=null;
        int coordinateMatches=0;
        for (MediaItem.EpisodeItem other : candidate.episodes) {
            if (other.season != actualSeason || other.number != episodeNumber
                    || !normalize(variant).equals(normalize(other.variant))) continue;
            if(++coordinateMatches>1)return null;
            String episodeName = normalize(episodeTitle);
            boolean titleMatches = !episodeName.isEmpty() && !other.title.isEmpty()
                    && episodeName.equals(normalize(other.title));
            boolean genericTitle = genericEpisodeTitle(episodeName);
            boolean datesPresent = episodeAirDateMs > 0L && other.airDateEpochMillis > 0L;
            boolean dateMatches = datesPresent
                    && episodeAirDateMs / 86_400_000L == other.airDateEpochMillis / 86_400_000L;
            if (datesPresent && !dateMatches) continue;
            if (!episodeTitle.isEmpty() && !other.title.isEmpty() && !titleMatches) continue;
            if (!(titleMatches && !genericTitle) && !dateMatches) continue;
            if (found != null) return null;
            found = other;
        }
        return found;
    }

    /** A search hit is a locator only; load details before admitting it. */
    boolean plausibleSearchHit(MediaItem hit) {
        if (hit == null || hit.kind != kind) return false;
        if (!claimedImdbId.isEmpty() && !hit.imdbId.isEmpty()
                && !claimedImdbId.equals(hit.imdbId)) return false;
        if (!verifiedImdbId.isEmpty() && verifiedImdbId.equals(hit.imdbId)) return true;
        if (!matchesKnownTitle(hit.title)) return false;
        String hitYear=premiereYear(hit.year,kind);
        if (!year.isEmpty() && !hitYear.isEmpty() && !year.equals(hitYear)) return false;
        return true;
    }

    private boolean sameTitleYear(String otherTitle, String otherYear) {
        return !year.isEmpty() && year.equals(premiereYear(otherYear,kind))
                && matchesKnownTitle(otherTitle);
    }

    private boolean matchesKnownTitle(String otherTitle) {
        String normalized = normalize(otherTitle);
        if (normalized.isEmpty()) return false;
        if (normalized.equals(normalize(title))) return true;
        for (String value : verifiedTitles) {
            if (normalized.equals(normalize(value))) return true;
        }
        return false;
    }

    List<String> searchTitles() {
        return verifiedTitles.isEmpty() ? java.util.Collections.singletonList(title) : verifiedTitles;
    }

    boolean strongMatch(MediaItem candidate) {
        return candidate != null && !verifiedImdbId.isEmpty() && verifiedImdbId.equals(candidate.imdbId)
                && matchesDetails(candidate);
    }

    /** A well-formed series release span supplies its premiere year, not an episode year. */
    static String premiereYear(String value,MediaKind kind){
        if(value==null)return "";
        String year=value.trim();
        if(year.matches("[0-9]{4}"))return year;
        if(kind!=MediaKind.SERIES)return "";
        java.util.regex.Matcher m=java.util.regex.Pattern.compile(
                "^([0-9]{4})\\s*[-\u2013\u2014]\\s*([0-9]{4})?$").matcher(year);
        if(!m.matches())return "";
        if(m.group(2)!=null && m.group(1).compareTo(m.group(2))>0)return "";
        return m.group(1);
    }

    private static boolean genericEpisodeTitle(String name) {
        return name.isEmpty()||name.matches("(episode|ep|e|chapter|part)([ ._-]*[0-9]+)?")
                ||name.matches("[0-9]+")||name.matches("s[0-9]+[ ._-]*e[0-9]+");
    }

    private static boolean validImdb(String id) { return id != null && id.matches("tt[0-9]{7,8}"); }

    private static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value.trim(), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String required(String value, int maximum) {
        String clean = bounded(value, maximum);
        if (clean.isEmpty()) throw new IllegalArgumentException("Required identity field missing");
        return clean;
    }

    private static String bounded(String value, int maximum) {
        if (value == null) return "";
        String clean = value.trim();
        if (clean.length() > maximum) throw new IllegalArgumentException("Identity field too large");
        return clean;
    }
}

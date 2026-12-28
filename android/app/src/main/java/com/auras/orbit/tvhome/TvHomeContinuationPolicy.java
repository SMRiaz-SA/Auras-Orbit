package com.auras.orbit.tvhome;

/** Launcher eligibility is deliberately separate from persistent local playback history. */
final class TvHomeContinuationPolicy {
    private TvHomeContinuationPolicy() {}
    static boolean eligible(String kind,String title,String episodeId,boolean next,
            long position,long duration,long engagement) {
        boolean series="SERIES".equalsIgnoreCase(kind);
        if(!series&&!"MOVIE".equalsIgnoreCase(kind))return false;
        if(title==null||title.trim().isEmpty()||engagement<=0)return false;
        if(series&&(episodeId==null||episodeId.trim().isEmpty()))return false;
        if(next)return series&&position==0;
        if(duration<=0||duration>Integer.MAX_VALUE||position<=0||position>=duration)return false;
        long start=series?120_000L:Math.min(120_000L,duration*3/100);
        // Conservative credits approximation, bounded for short episodes and films.
        long credits=Math.min(180_000L,duration/20);
        return position>start && duration-position>credits;
    }
}

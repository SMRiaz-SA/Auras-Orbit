package com.auras.orbit.tvhome;
import java.util.*;
/** Reconciliation algorithm: adapter exposes only package-owned, namespaced rows. */
final class TvHomeRowReconciler {
    private TvHomeRowReconciler(){}
    static long retryDelay(long base,int verificationFailures,long retryAfter,long now){
        long remaining=retryAfter-now;
        return verificationFailures>0 && verificationFailures<3 && remaining>0 && remaining<=3_600_000L
                ?Math.max(base,remaining):base;
    }
    static final class Row {
        final long id;
        final String key;
        Row(long id,String key){this.id=id;this.key=Objects.requireNonNull(key);}
    }
    interface Port<T>{
        List<Row> read();
        boolean current();
        boolean dismissed(String key);
        void delete(long id);
        boolean same(long id,T expected);
        void update(long id,T expected);
        void insert(String key,T expected);
    }
    private static void requireCurrent(Port<?> port){
        if(!port.current())throw new IllegalStateException("TV profile changed");
    }
    static <T> void reconcile(Map<String,T> desired,Port<T> port){
        requireCurrent(port);
        List<Row> initial=Objects.requireNonNull(port.read(),"TV lookup unavailable");
        Map<String,T> remaining=new LinkedHashMap<>(desired);
        for(Row row:initial){
            requireCurrent(port);
            T expected=remaining.remove(row.key);
            if(expected==null||port.dismissed(row.key)){
                requireCurrent(port);
                port.delete(row.id);
            } else if(!port.same(row.id,expected)){
                requireCurrent(port);
                boolean dismissed=port.dismissed(row.key);
                requireCurrent(port);
                if(dismissed)port.delete(row.id);
                else port.update(row.id,expected);
            }
        }
        for(Map.Entry<String,T> entry:remaining.entrySet()){
            requireCurrent(port);
            if(!port.dismissed(entry.getKey())){
                requireCurrent(port);
                port.insert(entry.getKey(),entry.getValue());
            }
        }
        requireCurrent(port);
        Set<String> seen=new HashSet<>();
        for(Row row:Objects.requireNonNull(port.read(),"TV readback unavailable")){
            requireCurrent(port);
            T expected=desired.get(row.key);
            if(expected==null||port.dismissed(row.key)||!seen.add(row.key)||!port.same(row.id,expected))
                throw new IllegalStateException("TV row reconciliation unconfirmed");
        }
        for(String key:desired.keySet())
            if(!port.dismissed(key)&&!seen.contains(key))
                throw new IllegalStateException("TV row missing after reconciliation");
        requireCurrent(port);
    }
}

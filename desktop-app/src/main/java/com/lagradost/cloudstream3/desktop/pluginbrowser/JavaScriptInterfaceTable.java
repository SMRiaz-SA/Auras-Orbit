package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.JavascriptInterface;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/** Main-frame bridge with document-scoped opaque Java object references. */
final class JavaScriptInterfaceTable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Entry(Object receiver, Map<String, List<Method>> methods) {}
    private static final int MAX_TRANSIENT_REFERENCES=1024;
    private final Map<String, String> names=new LinkedHashMap<>();
    private final Map<String, Entry> named=new LinkedHashMap<>();
    private final Map<String, Entry> transientEntries=new HashMap<>();
    private final IdentityHashMap<Object,String> identities=new IdentityHashMap<>();
    private final String generation=UUID.randomUUID().toString();
    private String document;

    JavaScriptInterfaceTable(Map<String, Object> objects) {
        objects.forEach((name,receiver)->{
            String id=identities.get(receiver);
            if(id==null){
                id=UUID.randomUUID().toString();
                named.put(id,entry(receiver));identities.put(receiver,id);
            }
            names.put(name,id);
        });
    }
    private static Entry entry(Object receiver){
        Map<String,List<Method>> methods=new LinkedHashMap<>();
        for(Method method:receiver.getClass().getMethods()){
            if(!method.isAnnotationPresent(JavascriptInterface.class)||
               Modifier.isStatic(method.getModifiers())||method.isBridge()||method.isSynthetic()||
               !supported(method.getReturnType(),true)||
               Arrays.stream(method.getParameterTypes()).anyMatch(t->!supported(t,false)))continue;
            if(!method.trySetAccessible())continue;
            methods.computeIfAbsent(method.getName(),k->new ArrayList<>()).add(method);
        }
        return new Entry(receiver,methods);
    }
    private Entry resolve(String id){
        Entry e=named.get(id);
        if(e==null)e=transientEntries.get(id);
        return Objects.requireNonNull(e);
    }
    private void resetDocument(String id){
        transientEntries.clear();identities.clear();
        named.forEach((key,e)->identities.put(e.receiver,key));
        document=id;
    }
    private void release(String id){
        Entry e=transientEntries.remove(id);
        if(e!=null)identities.remove(e.receiver);
    }
    private String retain(Object value){
        String id=identities.get(value);
        if(id!=null)return id;
        if(transientEntries.size()>=MAX_TRANSIENT_REFERENCES)
            throw new IllegalStateException("Too many live JavaScript object references");
        id=UUID.randomUUID().toString();
        transientEntries.put(id,entry(value));identities.put(value,id);return id;
    }

    private static boolean supported(Class<?> type, boolean returns) {
        if (type == void.class) return returns;
        if(type.isArray())return scalar(type.getComponentType());
        return true;
    }
    private static boolean scalar(Class<?> type){
        return type!=void.class&&(type.isPrimitive() || type == String.class ||
            type == Character.class || type == Boolean.class || type == Byte.class || type == Short.class ||
            type == Integer.class || type == Long.class || type == Float.class || type == Double.class);
    }

    String script() {
        if (names.isEmpty()) return "";
        try {
            Map<String,Object> descriptors=new LinkedHashMap<>();
            names.forEach((name,id)->descriptors.put(name,Map.of("id",id,"methods",List.copyOf(named.get(id).methods.keySet()))));
            return "(()=>{if(window!==window.top)return;const token="+JSON.writeValueAsString(generation)+
                ";const table="+JSON.writeValueAsString(descriptors)+
                ";const call=chrome.webview.hostObjects.sync.orbitBridge;"+
                "const doc=Array.from(crypto.getRandomValues(new Uint8Array(16)),n=>n.toString(16).padStart(2,'0')).join('');"+
                "const rpc=(op,id='',method='',args=[])=>{const r=JSON.parse(call.invokeAndroid(JSON.stringify([token,doc,op,id,method,args])));if(!r.ok)throw new Error('Android interface call failed');return r;};"+
                "rpc('open');const ids=new WeakMap(),wrappers=new Map();let sequence=0;"+
                "const registry=new FinalizationRegistry(({id,version})=>{const e=wrappers.get(id);if(e&&e.version===version&&!e.ref.deref()){wrappers.delete(id);try{rpc('release',id);}catch(_){}}});"+
                "const encode=(v,depth=0)=>{if(depth>1)throw new Error('Nested bridge values unsupported');"+
                "if(v!==null&&typeof v==='object'&&ids.has(v))return ['r',ids.get(v)];"+
                "if(v===undefined)return ['u'];if(v===null)return ['n'];"+
                "if(typeof v==='number')return Number.isFinite(v)?['v',v]:['f',String(v)];"+
                "if(typeof v==='string'||typeof v==='boolean')return ['v',v];"+
                "if(Array.isArray(v)||ArrayBuffer.isView(v)&&!(v instanceof DataView)||typeof v==='object'&&Number.isInteger(v.length)&&v.length>=0){"+
                "if(v.length>16384)throw new Error('Bridge array too large');return ['a',Array.from(v,x=>encode(x,depth+1))];}"+
                "throw new Error('Unsupported bridge argument');};"+
                "const decode=r=>r.kind==='undefined'?undefined:r.kind==='number'?Number(r.value):r.kind==='reference'?wrap(r.id,r.methods):r.value;"+
                "const wrap=(id,methods)=>{const current=wrappers.get(id)?.ref.deref();if(current)return current;"+
                "const object=Object.create(null);ids.set(object,id);const version=++sequence;"+
                "wrappers.set(id,{ref:new WeakRef(object),version});registry.register(object,{id,version});"+
                "for(const method of methods)Object.defineProperty(object,method,{enumerable:true,value:(...args)=>decode(rpc('invoke',ids.get(object),method,args.map(v=>encode(v))))});"+
                "return object;};"+
                "for(const [name,d] of Object.entries(table))Object.defineProperty(window,name,{value:wrap(d.id,d.methods),configurable:true});})();";
        } catch (Exception e) { throw new IllegalStateException("Cannot create JavaScript interface script", e); }
    }

    synchronized String invoke(String request) {
        try {
            JsonNode root=JSON.readTree(request);
            if(root==null||!root.isArray()||root.size()!=6||!generation.equals(root.get(0).asText())||
                !root.get(1).isTextual()||!root.get(1).textValue().matches("[0-9a-f]{32}")||
                !root.get(2).isTextual()||!root.get(3).isTextual()||!root.get(4).isTextual()||!root.get(5).isArray())
                throw new IllegalArgumentException("Invalid interface invocation");
            String doc=root.get(1).textValue(),op=root.get(2).textValue(),id=root.get(3).textValue();
            if(op.equals("open")){
                resetDocument(doc);
                return "{\"ok\":true}";
            }
            if(!doc.equals(document))throw new IllegalArgumentException("Stale document");
            if(op.equals("release")){
                release(id);
                return "{\"ok\":true}";
            }
            if(!op.equals("invoke"))throw new IllegalArgumentException("Invalid operation");
            Entry entry=resolve(id);
            List<Method> methods=Objects.requireNonNull(entry.methods.get(root.get(4).textValue()));
            JsonNode args=root.get(5);
            // Chromium Android Java Bridge selects the first annotated method
            // with the right arity, then performs conversion. Java reflection
            // order is VM-dependent; do not invent JavaScript type dispatch.
            Method chosen=null;
            for(Method method:methods){
                if(method.getParameterCount()==args.size()){chosen=method;break;}
            }
            if(chosen==null)throw new IllegalArgumentException("Unsupported interface arity");
            Object[] converted=new Object[args.size()];
            for(int i=0;i<converted.length;i++)
                converted[i]=convert(args.get(i),chosen.getParameterTypes()[i],true);
            Object result=chosen.invoke(entry.receiver,converted);
            var response=JSON.createObjectNode().put("ok",true);
            if(chosen.getReturnType()==void.class)response.put("kind","undefined");
            else if(result instanceof Character c)response.put("value",(int)c.charValue());
            else if(result instanceof Number n && !Double.isFinite(n.doubleValue())){
                response.put("kind","number");response.put("value",Double.toString(n.doubleValue()));
            }else if(result!=null&&!scalar(chosen.getReturnType())&&!chosen.getReturnType().isArray()){
                String idRef=retain(result);
                response.put("kind","reference").put("id",idRef);
                var methodsNode=response.putArray("methods");
                resolve(idRef).methods.keySet().forEach(methodsNode::add);
            }else response.set("value",JSON.valueToTree(result));
            return JSON.writeValueAsString(response);
        } catch (Exception failure) {
            // Never expose Java exception internals or class-loader details to a page.
            return "{\"ok\":false}";
        }
    }

    private Object convert(JsonNode encoded, Class<?> type, boolean coerce) {
        if(!encoded.isArray()||encoded.size()<1||encoded.size()>2||!encoded.get(0).isTextual())
            throw new IllegalArgumentException("Invalid argument envelope");
        String kind=encoded.get(0).textValue();
        JsonNode value=encoded.get(1);
        if((kind.equals("n")||kind.equals("u"))&&encoded.size()==1){
            if(type==String.class&&kind.equals("u"))return "undefined";
            if(!type.isPrimitive())return null;
            if(coerce)return numericOrBooleanZero(type);
            throw new IllegalArgumentException("Null primitive");
        }
        if(encoded.size()!=2)throw new IllegalArgumentException("Invalid argument payload");
        if(kind.equals("r")&&value.isTextual()){
            Object receiver=resolve(value.textValue()).receiver;
            if(!type.isPrimitive()&&type.isInstance(receiver))return receiver;
            throw new IllegalArgumentException("Wrong Java reference type");
        }
        if(type.isArray()&&kind.equals("a")&&value.isArray()&&value.size()<=16384){
            Class<?> component=type.getComponentType();
            Object result=Array.newInstance(component,value.size());
            for(int i=0;i<value.size();i++)Array.set(result,i,convert(value.get(i),component,coerce));
            return result;
        }
        if(kind.equals("v")){
            if(type==String.class&&value.isTextual())return value.textValue();
            if((type==Boolean.class||type==boolean.class)&&value.isBoolean())return value.booleanValue();
            if(value.isNumber()){
                if(type==double.class||type==Double.class)return value.doubleValue();
                if(type==float.class||type==Float.class)return value.floatValue();
                if(value.isIntegralNumber()&&value.canConvertToLong()){
                    long n=value.longValue();
                    if(type==long.class||type==Long.class)return n;
                    if((type==char.class||type==Character.class)&&n>=0&&n<=65535)return (char)n;
                    if((type==int.class||type==Integer.class)&&n>=Integer.MIN_VALUE&&n<=Integer.MAX_VALUE)return (int)n;
                    if((type==short.class||type==Short.class)&&n>=Short.MIN_VALUE&&n<=Short.MAX_VALUE)return (short)n;
                    if((type==byte.class||type==Byte.class)&&n>=Byte.MIN_VALUE&&n<=Byte.MAX_VALUE)return (byte)n;
                }
                if(coerce){
                    if(type==String.class)return value.asText();
                    return numericConversion(type,value.doubleValue(),value.isIntegralNumber());
                }
            }
            if(coerce&&(value.isTextual()||value.isBoolean())){
                if(type==String.class)return value.asText();
                return numericOrBooleanZero(type);
            }
        }
        if(kind.equals("f")&&value.isTextual()){
            double n=switch(value.textValue()){
                case "NaN"->Double.NaN;
                case "Infinity"->Double.POSITIVE_INFINITY;
                case "-Infinity"->Double.NEGATIVE_INFINITY;
                default->throw new IllegalArgumentException("Invalid nonfinite number");
            };
            if(type==double.class||type==Double.class)return n;
            if(type==float.class||type==Float.class)return (float)n;
            if(coerce)return numericConversion(type,n,false);
        }
        throw new IllegalArgumentException("Unsupported value conversion");
    }
    private static Object numericOrBooleanZero(Class<?> type){
        if(type==boolean.class||type==Boolean.class)return false;
        return numericConversion(type,0,true);
    }
    private static Object numericConversion(Class<?> type,double n,boolean integral){
        if(type==boolean.class||type==Boolean.class)return false;
        if(type==byte.class||type==Byte.class)return (byte)(int)n;
        if(type==short.class||type==Short.class)return (short)(int)n;
        if(type==char.class||type==Character.class)return integral?(char)(long)n:(char)0;
        if(type==int.class||type==Integer.class)return (int)n;
        if(type==long.class||type==Long.class)return (long)n;
        if(type==float.class||type==Float.class)return (float)n;
        if(type==double.class||type==Double.class)return n;
        throw new IllegalArgumentException("Unsupported primitive conversion");
    }
}
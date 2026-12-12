#include <windows.h>
#include <objbase.h>
#include <oleauto.h>
#include <initguid.h>
#include <WebView2.h>
#include <functional>
#include <iostream>
#include <string>
#include <atomic>
#include <vector>
#include <algorithm>
#include <map>
#include <memory>
#include <cmath>
#include <stdexcept>
#include <new>
#include <shlwapi.h>

template<class Interface, class... Args>
class Callback final : public Interface {
    std::atomic<ULONG> refs{1};
    IID iid;
    std::function<HRESULT(Args...)> fn;
public:
    Callback(REFIID id,std::function<HRESULT(Args...)> action):iid(id),fn(std::move(action)){}
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id, void** out) override {
        if (!out) return E_POINTER;
        *out=nullptr;
        if(IsEqualIID(id,IID_IUnknown)||IsEqualIID(id,iid)){*out=static_cast<Interface*>(this);AddRef();return S_OK;}
        return E_NOINTERFACE;
    }
    ULONG STDMETHODCALLTYPE AddRef() override{return ++refs;}
    ULONG STDMETHODCALLTYPE Release() override{ULONG n=--refs;if(!n)delete this;return n;}
    HRESULT STDMETHODCALLTYPE Invoke(Args... args) override{return fn(args...);}
};

// Experimental inline-document host. Not enabled for third-party plugins.
// Input: one bounded ASCII line LOAD <UTF-8 hex>, EVAL <UTF-8 hex>, or CLOSE.
// Output: READY, OK <UTF-8 hex>, or ERR <fixed category>. One in-flight request.
// This is a process containment foundation, NOT a network/OS security sandbox.
using EnvHandler=Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,HRESULT,ICoreWebView2Environment*>;
using CtrlHandler=Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,HRESULT,ICoreWebView2Controller*>;
using NavHandler=Callback<ICoreWebView2NavigationCompletedEventHandler,ICoreWebView2*,ICoreWebView2NavigationCompletedEventArgs*>;
using StartHandler=Callback<ICoreWebView2NavigationStartingEventHandler,ICoreWebView2*,ICoreWebView2NavigationStartingEventArgs*>;
using ScriptHandler=Callback<ICoreWebView2ExecuteScriptCompletedHandler,HRESULT,LPCWSTR>;
using ResourceHandler=Callback<ICoreWebView2WebResourceRequestedEventHandler,ICoreWebView2*,ICoreWebView2WebResourceRequestedEventArgs*>;
using PermissionHandler=Callback<ICoreWebView2PermissionRequestedEventHandler,ICoreWebView2*,ICoreWebView2PermissionRequestedEventArgs*>;
using WindowHandler=Callback<ICoreWebView2NewWindowRequestedEventHandler,ICoreWebView2*,ICoreWebView2NewWindowRequestedEventArgs*>;
using DownloadHandler=Callback<ICoreWebView2DownloadStartingEventHandler,ICoreWebView2*,ICoreWebView2DownloadStartingEventArgs*>;
using FailureHandler=Callback<ICoreWebView2ProcessFailedEventHandler,ICoreWebView2*,ICoreWebView2ProcessFailedEventArgs*>;
using CreateEnv=HRESULT (STDAPICALLTYPE*)(PCWSTR,PCWSTR,ICoreWebView2EnvironmentOptions*,ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler*);

constexpr size_t MAX_BYTES=256*1024;
constexpr size_t MAX_LINE=MAX_BYTES*2+16;
static ICoreWebView2Controller* controller=nullptr;
static ICoreWebView2Environment* environment=nullptr;
static ICoreWebView2* browser=nullptr;
static HWND host=nullptr;
static bool done=false,ready=false,loaded=false;
static bool networkMode=false;
static bool chromeEvents=false;
static std::wstring defaultUserAgent;
static bool webUri(const std::wstring& uri) {
    return _wcsnicmp(uri.c_str(),L"http://",7)==0 || _wcsnicmp(uri.c_str(),L"https://",8)==0;
}
enum class Pending {None,Load,Eval,Config};
static Pending pending=Pending::None;
static UINT64 loadNavigationId=0;
static UINT64 autonomousNavigationId=0;
static bool autonomousNetworkDocument=false;
static bool historyTraversal=false;
static bool indexedHistory=false;
static bool inlineHistoryRestore=false;
static std::wstring historySnapshot;
static size_t historyOffset=0;
static bool historyContainsInline=false;
static std::string loadTag;
static bool loadCancelled=false;
static bool autonomousCancelled=false;
static UINT64 overriddenNavigationId=0;
static bool priorAutonomousNetworkDocument=false;
// One document response, bound to the explicit navigation and cleared on
// completion. Never map a host or intercept arbitrary subresources.
static std::wstring inlineBase;
static std::wstring inlineHtml;
static bool inlineServed=false;
static ULONGLONG deadline=0;
static int result=1;
static std::string input;
static std::vector<std::function<void()>> unregisters;

static void send(const std::string& line){std::cout<<line<<std::endl;}
static void stop(int code,const char* message=nullptr){
    if(done)return;
    done=true;result=code;if(message)send(message);PostQuitMessage(code);
}
static bool check(HRESULT hr,const char* category){
    if(SUCCEEDED(hr))return true;
    stop(1,category);return false;
}
static int digit(char c){
    if(c>='0'&&c<='9')return c-'0';
    if(c>='a'&&c<='f')return c-'a'+10;
    if(c>='A'&&c<='F')return c-'A'+10;
    return -1;
}
static bool decode(const std::string& hex,std::wstring& out){
    if(hex.size()%2||hex.size()>MAX_BYTES*2)return false;
    std::string bytes;bytes.reserve(hex.size()/2);
    for(size_t i=0;i<hex.size();i+=2){
        int a=digit(hex[i]),b=digit(hex[i+1]);if(a<0||b<0)return false;
        char c=static_cast<char>((a<<4)|b);if(c==0)return false;bytes+=c;
    }
    if(bytes.empty()){out.clear();return true;}
    int n=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,bytes.data(),static_cast<int>(bytes.size()),nullptr,0);
    if(n<=0)return false;
    out.resize(n);
    return MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,bytes.data(),static_cast<int>(bytes.size()),out.data(),n)==n;
}
static bool encode(LPCWSTR value,std::string& hex){
    if(!value)return false;
    int n=WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,value,-1,nullptr,0,nullptr,nullptr);
    if(n<=0||static_cast<size_t>(n-1)>MAX_BYTES)return false;
    std::string bytes(n,'\0');
    if(WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,value,-1,bytes.data(),n,nullptr,nullptr)!=n)return false;
    constexpr char table[]="0123456789abcdef";
    hex.reserve((n-1)*2);
    for(int i=0;i<n-1;i++){unsigned char c=bytes[i];hex+=table[c>>4];hex+=table[c&15];}
    return true;
}
static void complete(const std::string& message){
    pending=Pending::None;deadline=0;historyTraversal=false;indexedHistory=false;inlineHistoryRestore=false;
    loadTag.clear();loadCancelled=false;
    inlineBase.clear();inlineHtml.clear();inlineServed=false;
    send(message);
}



// A Chromium history entry can contain an entire encoded inline document.
// Page the single immutable snapshot through the existing bounded transport;
// don't truncate history or change the normal command-frame limit.
static void sendHistoryChunk(){
    if(historyOffset>=historySnapshot.size()){
        historySnapshot.clear();historyOffset=0;complete("OK ");return;
    }
    size_t end=std::min(historyOffset+static_cast<size_t>(32768),historySnapshot.size());
    if(end<historySnapshot.size()&&historySnapshot[end-1]>=0xD800&&historySnapshot[end-1]<=0xDBFF)--end;
    std::wstring chunk=historySnapshot.substr(historyOffset,end-historyOffset);
    std::string hex;
    if(!encode(chunk.c_str(),hex)){historySnapshot.clear();historyOffset=0;complete("ERR HISTORY_UNAVAILABLE");return;}
    historyOffset=end;complete("OK "+hex);
}
// Own the spool path for exactly the lifetime of the response IStream,
// including any cloned streams WebView2 retains.
struct ResponseSpool {
    std::wstring path;
    explicit ResponseSpool(std::wstring value):path(std::move(value)){}
    ~ResponseSpool(){DeleteFileW(path.c_str());}
};
class ResponseStream final : public IStream {
    std::atomic<ULONG> refs{1};
    IStream* inner;
    std::shared_ptr<ResponseSpool> spool;
public:
    ResponseStream(IStream* stream,std::shared_ptr<ResponseSpool> file):inner(stream),spool(std::move(file)){}
    ~ResponseStream(){inner->Release();}
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid,void** out) override{
        if(!out)return E_POINTER;*out=nullptr;
        if(!IsEqualIID(iid,IID_IUnknown)&&!IsEqualIID(iid,IID_IStream)&&!IsEqualIID(iid,IID_ISequentialStream))return E_NOINTERFACE;
        *out=static_cast<IStream*>(this);AddRef();return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override{return ++refs;}
    ULONG STDMETHODCALLTYPE Release() override{ULONG count=--refs;if(!count)delete this;return count;}
    HRESULT STDMETHODCALLTYPE Read(void* p,ULONG n,ULONG* read) override{return inner->Read(p,n,read);}
    HRESULT STDMETHODCALLTYPE Write(const void* p,ULONG n,ULONG* written) override{return inner->Write(p,n,written);}
    HRESULT STDMETHODCALLTYPE Seek(LARGE_INTEGER n,DWORD origin,ULARGE_INTEGER* pos) override{return inner->Seek(n,origin,pos);}
    HRESULT STDMETHODCALLTYPE SetSize(ULARGE_INTEGER n) override{return inner->SetSize(n);}
    HRESULT STDMETHODCALLTYPE CopyTo(IStream* other,ULARGE_INTEGER n,ULARGE_INTEGER* read,ULARGE_INTEGER* written) override{return inner->CopyTo(other,n,read,written);}
    HRESULT STDMETHODCALLTYPE Commit(DWORD flags) override{return inner->Commit(flags);}
    HRESULT STDMETHODCALLTYPE Revert() override{return inner->Revert();}
    HRESULT STDMETHODCALLTYPE LockRegion(ULARGE_INTEGER offset,ULARGE_INTEGER length,DWORD type) override{return inner->LockRegion(offset,length,type);}
    HRESULT STDMETHODCALLTYPE UnlockRegion(ULARGE_INTEGER offset,ULARGE_INTEGER length,DWORD type) override{return inner->UnlockRegion(offset,length,type);}
    HRESULT STDMETHODCALLTYPE Stat(STATSTG* stat,DWORD flags) override{return inner->Stat(stat,flags);}
    HRESULT STDMETHODCALLTYPE Clone(IStream** out) override{
        if(!out)return E_POINTER;*out=nullptr;
        IStream* copy=nullptr;HRESULT hr=inner->Clone(&copy);
        if(FAILED(hr))return hr;if(!copy)return E_FAIL;
        auto wrapped=new(std::nothrow) ResponseStream(copy,spool);
        if(!wrapped){copy->Release();return E_OUTOFMEMORY;}
        *out=wrapped;return S_OK;
    }
};
static HRESULT openResponseSpool(const std::wstring& path,IStream** out){
    *out=nullptr;
    auto spool=std::make_shared<ResponseSpool>(path);
    IStream* inner=nullptr;
    HRESULT hr=SHCreateStreamOnFileEx(path.c_str(),STGM_READ|STGM_SHARE_DENY_WRITE,FILE_ATTRIBUTE_NORMAL,FALSE,nullptr,&inner);
    if(FAILED(hr))return hr;
    if(!inner)return E_FAIL;
    auto wrapped=new(std::nothrow) ResponseStream(inner,spool);
    if(!wrapped){inner->Release();return E_OUTOFMEMORY;}
    *out=wrapped;return S_OK;
}

struct ResourcePending {
    ICoreWebView2WebResourceRequestedEventArgs* args;
    ICoreWebView2Deferral* deferral;
    ULONGLONG deadline;
    UINT64 overrideNavigationId;
};
static std::map<std::string,ResourcePending> resources;
static unsigned long long resourceSequence=0;
static bool interceptEnabled=false;
static bool interceptMetadata=false;
static std::wstring topRequestUri,topRequestMethod;
static BOOL topRequestRedirect=FALSE,topRequestGesture=FALSE;
static HRESULT failResource(const ResourcePending& item,int status,LPCWSTR reason){
    ICoreWebView2WebResourceResponse* response=nullptr;
    HRESULT hr=environment->CreateWebResourceResponse(nullptr,status,reason,L"Cache-Control: no-store\r\n",&response);
    if(SUCCEEDED(hr)&&response)hr=item.args->put_Response(response);
    else if(SUCCEEDED(hr))hr=E_FAIL;
    if(response)response->Release();
    return hr;
}
static void finishResource(const ResourcePending& item){
    item.deferral->Complete();item.deferral->Release();item.args->Release();
}
static std::wstring spoolPath(const std::string& tag){
    return L"resource-"+std::wstring(tag.begin(),tag.end())+L".body";
}
static bool resourceReply(const std::string& line){
    if(line.rfind("RESOURCE_RETURN ",0)!=0)return false;
    auto split=line.find(' ',16);
    if(split==std::string::npos){stop(1,"ERR RESOURCE_REPLY");return true;}
    auto tag=line.substr(16,split-16);
    auto it=resources.find(tag);
    if(it==resources.end()){
        // A timed-out or cancelled request may finish late. Accept only a
        // canonical identifier previously issued by this host.
        bool issued=false;
        try{
            size_t consumed=0;auto id=std::stoull(tag,&consumed);
            issued=consumed==tag.size()&&id>0&&id<=resourceSequence&&std::to_string(id)==tag;
        }catch(...){}
        if(!issued)stop(1,"ERR RESOURCE_REPLY");
        else DeleteFileW(spoolPath(tag).c_str());
        return true;
    }
    auto item=it->second;resources.erase(it);
    std::wstring value;
    bool valid=decode(line.substr(split+1),value);
    HRESULT hr=valid?S_OK:E_FAIL;
    if(valid&&value==L"OVERRIDE"){
        if(item.overrideNavigationId!=0&&(item.overrideNavigationId==autonomousNavigationId||
            (pending==Pending::Load&&item.overrideNavigationId==loadNavigationId))){
            overriddenNavigationId=item.overrideNavigationId;
            hr=failResource(item,204,L"No Content");
        }else hr=E_FAIL;
    }else if(valid&&value!=L"PASS"){
        auto first=value.find(L'\n');
        auto second=first==std::wstring::npos?first:value.find(L'\n',first+1);
        int code=0;
        if(first!=3||second==std::wstring::npos)hr=E_FAIL;
        else{
            for(size_t i=0;i<3;i++){
                if(value[i]<L'0'||value[i]>L'9'){hr=E_FAIL;break;}
                code=code*10+(value[i]-L'0');
            }
            if(code<100||code>599||(code>=300&&code<=399))hr=E_FAIL;
        }
        IStream* stream=nullptr;
        ICoreWebView2WebResourceResponse* response=nullptr;
        if(SUCCEEDED(hr)){
            auto path=spoolPath(tag);
            hr=openResponseSpool(path,&stream);
        }
        if(SUCCEEDED(hr))hr=environment->CreateWebResourceResponse(stream,code,
            value.substr(first+1,second-first-1).c_str(),value.substr(second+1).c_str(),&response);
        if(SUCCEEDED(hr)&&response)hr=item.args->put_Response(response);
        else if(SUCCEEDED(hr))hr=E_FAIL;
        if(response)response->Release();if(stream)stream->Release();
    }
    if(FAILED(hr)){
        DeleteFileW(spoolPath(tag).c_str());
        // A plugin callback failure is a failed resource, not a failed
        // browser. Never fall through to the original network request.
        if(FAILED(failResource(item,502,L"Resource interception failed")))stop(1,"ERR RESOURCE_INTERCEPTION");
    }
    finishResource(item);
    return true;
}
static HRESULT deferResource(ICoreWebView2WebResourceRequestedEventArgs* args,const std::wstring& uri){
    if(resources.size()>=80){
        ICoreWebView2WebResourceResponse* response=nullptr;
        HRESULT hr=environment->CreateWebResourceResponse(nullptr,503,L"Resource queue full",L"Cache-Control: no-store\r\n",&response);
        if(SUCCEEDED(hr)&&response)hr=args->put_Response(response);else hr=E_FAIL;
        if(response)response->Release();return hr;
    }
    std::wstring payload=uri;
    UINT64 overrideId=0;
    if(interceptMetadata){
        ICoreWebView2WebResourceRequest* req=nullptr;
        ICoreWebView2HttpRequestHeaders* headers=nullptr;
        ICoreWebView2HttpHeadersCollectionIterator* it=nullptr;
        LPWSTR method=nullptr;
        HRESULT status=args->get_Request(&req);
        if(SUCCEEDED(status)&&req)status=req->get_Method(&method);else status=E_FAIL;
        if(SUCCEEDED(status)&&method)status=req->get_Headers(&headers);else status=E_FAIL;
        if(SUCCEEDED(status)&&headers)status=headers->GetIterator(&it);else status=E_FAIL;
        std::wstring fields,dest;
        BOOL more=FALSE;
        if(SUCCEEDED(status)&&it)status=it->get_HasCurrentHeader(&more);else status=E_FAIL;
        while(SUCCEEDED(status)&&more){
            LPWSTR name=nullptr,value=nullptr;
            status=it->GetCurrentHeader(&name,&value);
            if(SUCCEEDED(status)&&name&&value){
                std::wstring n(name),v(value);
                if(n.find_first_of(L"\r\n\t")!=std::wstring::npos||v.find_first_of(L"\r\n")!=std::wstring::npos)status=E_FAIL;
                else{
                    if(_wcsicmp(name,L"Sec-Fetch-Dest")==0)dest=v;
                    fields+=n+L"\t"+v+L"\n";
                }
            }else status=E_FAIL;
            if(name)CoTaskMemFree(name);if(value)CoTaskMemFree(value);
            if(SUCCEEDED(status))status=it->MoveNext(&more);
        }
        COREWEBVIEW2_WEB_RESOURCE_CONTEXT context=COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL;
        if(SUCCEEDED(status))status=args->get_ResourceContext(&context);
        // Correlate a document request with the native top-level navigation
        // event. Fetch destination distinguishes iframe documents.
        bool main=context==COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT&&uri==topRequestUri&&
            (pending==Pending::Load||autonomousNavigationId!=0)&&(dest.empty()||dest==L"document");
        if(SUCCEEDED(status)&&method){
            payload+=L"\n"+std::wstring(method)+L"\n";
            payload+=main?L"1":L"0";
            payload+=main&&topRequestRedirect?L"1":L"0";
            payload+=main&&topRequestGesture?L"1":L"0";
            if(main&&std::wstring(method)==L"GET"){
                if(autonomousNavigationId!=0)overrideId=autonomousNavigationId;
                else if(topRequestRedirect&&pending==Pending::Load)overrideId=loadNavigationId;
            }
            payload+=overrideId?L"1":L"0";
            payload+=L"\n"+fields;
        }
        if(method)CoTaskMemFree(method);if(it)it->Release();if(headers)headers->Release();if(req)req->Release();
        if(FAILED(status))return status;
    }
    std::string hex;
    if(!encode(payload.c_str(),hex))return E_FAIL;
    ICoreWebView2Deferral* deferral=nullptr;
    HRESULT hr=args->GetDeferral(&deferral);
    if(FAILED(hr)||!deferral)return E_FAIL;
    auto tag=std::to_string(++resourceSequence);
    args->AddRef();
    resources.emplace(tag,ResourcePending{args,deferral,GetTickCount64()+30000,overrideId});
    send(std::string(interceptMetadata?"REQUEST ":"RESOURCE ")+tag+" "+hex);
    return S_OK;
}
static void releaseResources(){
    for(auto& entry:resources){
        entry.second.deferral->Complete();
        entry.second.deferral->Release();
        entry.second.args->Release();
    }
    resources.clear();
}

static std::wstring bridgeScript;
static bool bridgeActive=false;
static unsigned long long bridgeSequence=0;
static std::vector<std::string> deferred;
static bool readPipe(){
    HANDLE pipe=GetStdHandle(STD_INPUT_HANDLE);DWORD available=0;
    if(!PeekNamedPipe(pipe,nullptr,0,nullptr,&available,nullptr))return false;
    if(available){
        char bytes[8192];DWORD count=0;
        if(!ReadFile(pipe,bytes,std::min<DWORD>(available,sizeof(bytes)),&count,nullptr)||!count)return false;
        input.append(bytes,count);
        if(input.size()>MAX_LINE+8192){stop(1,"ERR FRAME_LIMIT");return false;}
    }
    return true;
}
static bool takeLine(std::string& line){
    auto newline=input.find('\n');
    if(newline==std::string::npos)return false;
    line=input.substr(0,newline);input.erase(0,newline+1);
    if(!line.empty()&&line.back()=='\r')line.pop_back();
    return true;
}
// Only a single typed dispatch member is visible; no native objects or arbitrary
// reflection are reachable. The Java worker validates the registered method table.
class BridgeDispatch final : public IDispatch {
    std::atomic<ULONG> refs{1};
public:
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id,void** out) override{
        if(!out)return E_POINTER;*out=nullptr;
        if(IsEqualIID(id,IID_IUnknown)||IsEqualIID(id,IID_IDispatch)){*out=static_cast<IDispatch*>(this);AddRef();return S_OK;}
        return E_NOINTERFACE;
    }
    ULONG STDMETHODCALLTYPE AddRef() override{return ++refs;}
    ULONG STDMETHODCALLTYPE Release() override{auto n=--refs;if(!n)delete this;return n;}
    HRESULT STDMETHODCALLTYPE GetTypeInfoCount(UINT* n) override{if(!n)return E_POINTER;*n=0;return S_OK;}
    HRESULT STDMETHODCALLTYPE GetTypeInfo(UINT,LCID,ITypeInfo**) override{return E_NOTIMPL;}
    HRESULT STDMETHODCALLTYPE GetIDsOfNames(REFIID,LPOLESTR* names,UINT n,LCID,DISPID* ids) override{
        if(!names||!ids||n!=1||wcscmp(names[0],L"invokeAndroid")!=0)return DISP_E_UNKNOWNNAME;
        ids[0]=1;return S_OK;
    }
    HRESULT STDMETHODCALLTYPE Invoke(DISPID id,REFIID,LCID,WORD flags,DISPPARAMS* p,VARIANT* out,EXCEPINFO*,UINT*) override{
        if(id!=1||!(flags&DISPATCH_METHOD)||!bridgeActive)return DISP_E_MEMBERNOTFOUND;
        if(!p||p->cArgs!=1||p->cNamedArgs||!out)return DISP_E_BADPARAMCOUNT;
        auto& arg=p->rgvarg[0];
        if(arg.vt!=VT_BSTR||!arg.bstrVal||SysStringLen(arg.bstrVal)!=wcslen(arg.bstrVal))return DISP_E_TYPEMISMATCH;
        std::string hex;
        if(!encode(arg.bstrVal,hex))return DISP_E_TYPEMISMATCH;
        auto tag=std::to_string(++bridgeSequence);
        send("CALL "+tag+" "+hex);
        const auto until=GetTickCount64()+12000;
        // Synchronous COM dispatch deliberately never pumps the WebView STA
        // or invokes WebView APIs while the renderer waits for this result.
        while(!done&&GetTickCount64()<until){
            if(!readPipe()){stop(1);return E_FAIL;}
            std::string line;
            while(takeLine(line)){
                const std::string prefix="RETURN "+tag+" ";
                if(line.rfind(prefix,0)==0){
                    std::wstring result;
                    if(!decode(line.substr(prefix.size()),result)){stop(1,"ERR BRIDGE_RESPONSE");return E_FAIL;}
                    VariantInit(out);
                    out->vt=VT_BSTR;
                    out->bstrVal=SysAllocStringLen(result.data(),static_cast<UINT>(result.size()));
                    return out->bstrVal?S_OK:E_OUTOFMEMORY;
                }
                if(line.rfind("RETURN ",0)==0||deferred.size()>=4){stop(1,"ERR BRIDGE_PROTOCOL");return E_FAIL;}
                deferred.push_back(std::move(line));
            }
            Sleep(2);
        }
        stop(1,"ERR BRIDGE_DEADLINE");return E_FAIL;
    }
};
using DocumentScriptHandler=Callback<ICoreWebView2AddScriptToExecuteOnDocumentCreatedCompletedHandler,HRESULT,LPCWSTR>;
static void configureBridge(const std::wstring& script){
    if(!networkMode){complete("ERR SETTINGS");return;}
    if(!bridgeScript.empty()){
        if(FAILED(browser->RemoveScriptToExecuteOnDocumentCreated(bridgeScript.c_str()))){complete("ERR SETTINGS");return;}
        bridgeScript.clear();
    }
    if(!bridgeActive&&!script.empty()){
        ICoreWebView2Settings* settings=nullptr;
        HRESULT hr=browser->get_Settings(&settings);
        if(SUCCEEDED(hr)&&settings)hr=settings->put_AreHostObjectsAllowed(TRUE);else hr=E_FAIL;
        if(settings)settings->Release();
        if(FAILED(hr)){complete("ERR SETTINGS");return;}
        VARIANT object;VariantInit(&object);object.vt=VT_DISPATCH;object.pdispVal=new BridgeDispatch();
        hr=browser->AddHostObjectToScript(L"orbitBridge",&object);
        VariantClear(&object);
        if(FAILED(hr)){complete("ERR SETTINGS");return;}
        bridgeActive=true;
    }
    if(script.empty()){
        if(bridgeActive&&FAILED(browser->RemoveHostObjectFromScript(L"orbitBridge"))){complete("ERR SETTINGS");return;}
        bridgeActive=false;
        ICoreWebView2Settings* settings=nullptr;
        HRESULT hr=browser->get_Settings(&settings);
        if(SUCCEEDED(hr)&&settings)hr=settings->put_AreHostObjectsAllowed(FALSE);else hr=E_FAIL;
        if(settings)settings->Release();
        complete(SUCCEEDED(hr)?"OK ":"ERR SETTINGS");return;
    }
    pending=Pending::Config;deadline=GetTickCount64()+10000;
    auto handler=new DocumentScriptHandler(IID_ICoreWebView2AddScriptToExecuteOnDocumentCreatedCompletedHandler,
        [](HRESULT hr,LPCWSTR id)->HRESULT{
            if(done||pending!=Pending::Config)return S_OK;
            if(FAILED(hr)||!id)complete("ERR SETTINGS");
            else{bridgeScript=id;complete("OK ");}
            return S_OK;
        });
    HRESULT hr=browser->AddScriptToExecuteOnDocumentCreated(script.c_str(),handler);
    handler->Release();
    if(FAILED(hr))complete("ERR SETTINGS");
}

static void navigationEvent(const char* kind,const std::wstring& uri,const std::wstring& title=L""){
    std::string urlHex,titleHex;
    if(!encode(uri.c_str(),urlHex)||!encode(title.c_str(),titleHex)||
        urlHex.size()+titleHex.size()+32>MAX_LINE){stop(1,"ERR EVENT_FRAME");return;}
    send(std::string("EVENT ")+kind+" "+urlHex+" "+titleHex);
}
static HRESULT navigateWithRequest(const std::wstring& uri,const std::wstring& headers,LPCWSTR method,IStream* body){
    ICoreWebView2Environment2* env=nullptr;
    ICoreWebView2_2* view=nullptr;
    ICoreWebView2WebResourceRequest* req=nullptr;
    HRESULT hr=environment->QueryInterface(IID_ICoreWebView2Environment2,reinterpret_cast<void**>(&env));
    if(SUCCEEDED(hr))hr=env->CreateWebResourceRequest(uri.c_str(),method,body,headers.c_str(),&req);
    if(SUCCEEDED(hr))hr=browser->QueryInterface(IID_ICoreWebView2_2,reinterpret_cast<void**>(&view));
    if(SUCCEEDED(hr))hr=view->NavigateWithWebResourceRequest(req);
    if(view)view->Release();if(req)req->Release();if(env)env->Release();
    return hr;
}

using CookiesHandler=Callback<ICoreWebView2GetCookiesCompletedHandler,HRESULT,ICoreWebView2CookieList*>;
static ICoreWebView2CookieManager* cookieManager(){
    ICoreWebView2_2* extended=nullptr;
    ICoreWebView2CookieManager* manager=nullptr;
    HRESULT hr=browser->QueryInterface(IID_ICoreWebView2_2,reinterpret_cast<void**>(&extended));
    if(SUCCEEDED(hr)&&extended)hr=extended->get_CookieManager(&manager);
    if(extended)extended->Release();
    if(FAILED(hr)&&manager){manager->Release();manager=nullptr;}
    return manager;
}
static void cookieCommand(const std::string& op,const std::wstring& value){
    if(!networkMode){complete("ERR COOKIE_MODE");return;}
    auto raw=cookieManager();
    if(!raw){complete("ERR COOKIE_MANAGER");return;}
    auto manager=std::shared_ptr<ICoreWebView2CookieManager>(raw,[](auto* p){p->Release();});
    if(op=="COOKIESET"||op=="COOKIEDELETE"){
        std::vector<std::wstring> fields;size_t start=0;
        for(;;){auto end=value.find(L'\t',start);fields.push_back(value.substr(start,end-start));if(end==std::wstring::npos)break;start=end+1;}
        if(fields.size()!=9){complete("ERR COOKIE_PAYLOAD");return;}
        if(fields[0].empty()||fields[2].empty()||fields[3].empty()||
            fields[0].find_first_of(L"\r\n")!=std::wstring::npos||fields[1].find_first_of(L"\r\n")!=std::wstring::npos){complete("ERR COOKIE_PAYLOAD");return;}
        if(op=="COOKIEDELETE"){
            HRESULT hr=manager->DeleteCookiesWithDomainAndPath(fields[0].c_str(),fields[2].c_str(),fields[3].c_str());
            complete(SUCCEEDED(hr)?"OK ":"ERR COOKIE_DELETE");return;
        }
        if((fields[5]!=L"0"&&fields[5]!=L"1")||(fields[6]!=L"0"&&fields[6]!=L"1")||
            (fields[7]!=L"0"&&fields[7]!=L"1")||
            (fields[8]!=L"-1"&&fields[8]!=L"0"&&fields[8]!=L"1"&&fields[8]!=L"2")){
            complete("ERR COOKIE_PAYLOAD");return;
        }
        double expiry=0;
        try{size_t used=0;expiry=std::stod(fields[4],&used);if(used!=fields[4].size()||!std::isfinite(expiry))throw std::invalid_argument("expiry");}
        catch(...){complete("ERR COOKIE_PAYLOAD");return;}
        ICoreWebView2Cookie* cookie=nullptr;
        HRESULT hr=manager->CreateCookie(fields[0].c_str(),fields[1].c_str(),fields[2].c_str(),fields[3].c_str(),&cookie);
        if(SUCCEEDED(hr)&&!cookie)hr=E_FAIL;
        if(SUCCEEDED(hr))hr=cookie->put_IsSecure(fields[5]==L"1");
        if(SUCCEEDED(hr))hr=cookie->put_IsHttpOnly(fields[6]==L"1");
        if(SUCCEEDED(hr)&&fields[7]==L"1")hr=cookie->put_Expires(expiry/1000.0);
        if(SUCCEEDED(hr)&&fields[8]!=L"-1")hr=cookie->put_SameSite(static_cast<COREWEBVIEW2_COOKIE_SAME_SITE_KIND>(std::stoi(fields[8])));
        if(SUCCEEDED(hr))hr=manager->AddOrUpdateCookie(cookie);
        if(cookie)cookie->Release();
        complete(SUCCEEDED(hr)?"OK ":"ERR COOKIE_SET");return;
    }
    if(op=="COOKIEGET"&&!value.empty()&&!webUri(value)){complete("ERR COOKIE_PAYLOAD");return;}
    if(op=="COOKIECLEAR"&&value!=L"all"&&value!=L"session"){complete("ERR COOKIE_PAYLOAD");return;}
    pending=Pending::Config;deadline=GetTickCount64()+10000;
    auto cb=new CookiesHandler(IID_ICoreWebView2GetCookiesCompletedHandler,[manager,op,value](HRESULT hr,ICoreWebView2CookieList* list){
        if(done)return S_OK;
        UINT count=0;
        if(SUCCEEDED(hr)&&list)hr=list->get_Count(&count);else hr=E_FAIL;
        if(op=="COOKIEHAS"){
            complete(FAILED(hr)?"ERR COOKIE_QUERY":(count?"OK 31":"OK 30"));return S_OK;
        }
        std::wstring rows;bool removed=false;
        for(UINT i=0;SUCCEEDED(hr)&&i<count;i++){
            ICoreWebView2Cookie* cookie=nullptr;
            hr=list->GetValueAtIndex(i,&cookie);
            if(SUCCEEDED(hr)&&!cookie)hr=E_FAIL;
            BOOL session=FALSE,secure=FALSE,httpOnly=FALSE;double expires=0;
            COREWEBVIEW2_COOKIE_SAME_SITE_KIND sameSite=COREWEBVIEW2_COOKIE_SAME_SITE_KIND_LAX;
            if(SUCCEEDED(hr))hr=cookie->get_IsSession(&session);
            if(SUCCEEDED(hr)&&op=="COOKIECLEAR"){
                if(value==L"all"||session){hr=manager->DeleteCookie(cookie);if(SUCCEEDED(hr))removed=true;}
            }else if(SUCCEEDED(hr)){
                LPWSTR name=nullptr,val=nullptr,domain=nullptr,path=nullptr;
                hr=cookie->get_Name(&name);
                if(SUCCEEDED(hr))hr=cookie->get_Value(&val);
                if(SUCCEEDED(hr))hr=cookie->get_Domain(&domain);
                if(SUCCEEDED(hr))hr=cookie->get_Path(&path);
                if(SUCCEEDED(hr))hr=cookie->get_IsSecure(&secure);
                if(SUCCEEDED(hr))hr=cookie->get_IsHttpOnly(&httpOnly);
                if(SUCCEEDED(hr))hr=cookie->get_Expires(&expires);
                if(SUCCEEDED(hr))hr=cookie->get_SameSite(&sameSite);
                if(SUCCEEDED(hr)&&name&&val&&domain&&path){
                    for(auto field:{name,val,domain,path})if(std::wstring(field).find_first_of(L"\t\r\n")!=std::wstring::npos)hr=E_FAIL;
                    if(SUCCEEDED(hr)){
                        rows+=std::wstring(name)+L"\t"+val+L"\t"+domain+L"\t"+path+L"\t"+
                            std::to_wstring(session?0LL:std::llround(expires*1000.0))+L"\t"+
                            (secure?L"1":L"0")+L"\t"+(httpOnly?L"1":L"0")+L"\t"+
                            (session?L"0":L"1")+L"\t"+std::to_wstring(static_cast<int>(sameSite))+L"\n";
                    }
                }else if(SUCCEEDED(hr))hr=E_FAIL;
                for(auto field:{name,val,domain,path})if(field)CoTaskMemFree(field);
            }
            if(cookie)cookie->Release();
        }
        std::string hex;
        if(SUCCEEDED(hr)&&encode(op=="COOKIECLEAR"?(removed?L"1":L"0"):rows.c_str(),hex))complete("OK "+hex);
        else complete("ERR COOKIE_QUERY");
        return S_OK;
    });
    HRESULT hr=manager->GetCookies(op=="COOKIECLEAR"||op=="COOKIEHAS"?L"":value.c_str(),cb);
    cb->Release();
    if(FAILED(hr))complete("ERR COOKIE_QUERY");
}

static void cancelResources(){
    while(!resources.empty()){
        auto it=resources.begin();
        auto tag=it->first;auto item=it->second;resources.erase(it);
        failResource(item,499,L"Navigation cancelled");
        finishResource(item);
        send("RESOURCE_CANCEL "+tag);
    }
}
static void stopNavigation(const std::string& tag){
    if(pending==Pending::Load&&tag!="0"&&tag==loadTag){
        loadCancelled=true;
        // If NavigationStarting has not yet bound a native navigation ID,
        // cancel there instead of allowing a late start to bind to a new load.
        if(loadNavigationId!=0){
            if(FAILED(browser->Stop())){stop(1,"ERR STOP_FAILED");return;}
            cancelResources();
        }
        return;
    }
    if(tag=="0"&&pending!=Pending::Load){
        if(autonomousNavigationId!=0)autonomousCancelled=true;
        if(FAILED(browser->Stop())){stop(1,"ERR STOP_FAILED");return;}
        cancelResources();
    }
}
static void command(const std::string& rawLine){
    if(rawLine.rfind("STOP ",0)==0){stopNavigation(rawLine.substr(5));return;}
    std::string line=rawLine;
    if(line=="CLOSE"){stop(0,"OK ");return;}
    if(pending!=Pending::None){stop(1,"ERR PROTOCOL_BUSY");return;}
    if(line.rfind("NAVREQ ",0)==0){
        auto end=line.find(' ',7);
        if(end==std::string::npos){complete("ERR INVALID_COMMAND");return;}
        auto tag=line.substr(7,end-7);
        if(tag.empty()||tag.size()>20||tag[0]=='0'||tag.find_first_not_of("0123456789")!=std::string::npos){
            complete("ERR INVALID_COMMAND");return;
        }
        line=line.substr(end+1);
        auto opEnd=line.find(' ');
        auto navOp=line.substr(0,opEnd);
        if(navOp!="LOAD"&&navOp!="LOADBASE"&&navOp!="NAVIGATE"&&navOp!="NAVHEADERS"&&
           navOp!="POST"&&navOp!="BACK"&&navOp!="FORWARD"&&navOp!="RELOAD"&&navOp!="HISTORYGO"&&navOp!="RELOADINLINE"&&navOp!="PUSHBASE"){
            complete("ERR INVALID_COMMAND");return;
        }
        loadTag=tag;loadCancelled=false;
    }
    auto split=line.find(' ');
    if(split==std::string::npos){complete("ERR INVALID_COMMAND");return;}
    auto op=line.substr(0,split);std::wstring value;
    if(!decode(line.substr(split+1),value)){complete("ERR INVALID_PAYLOAD");return;}
    if(op=="COOKIEJSON"){
        // CDP exposes partition metadata that the pinned COM cookie interface
        // does not. Never flatten partitioned cookies into a plain HTTP jar.
        if(!networkMode||(!value.empty()&&(!webUri(value)||value.find_first_of(L"\\\"\r\n")!=std::wstring::npos))){
            complete("ERR COOKIE_PAYLOAD");return;
        }
        std::wstring params=value.empty()?L"{}":L"{\"urls\":[\""+value+L"\"]}";
        pending=Pending::Config;deadline=GetTickCount64()+10000;
        using Handler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto cb=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [](HRESULT hr,LPCWSTR json)->HRESULT{
                if(done||pending!=Pending::Config)return S_OK;
                if(FAILED(hr)||!json){complete("ERR COOKIE_QUERY");return S_OK;}
                historySnapshot=json;historyOffset=0;sendHistoryChunk();return S_OK;
            });
        HRESULT hr=browser->CallDevToolsProtocolMethod(value.empty()?L"Storage.getCookies":L"Network.getCookies",params.c_str(),cb);
        cb->Release();if(FAILED(hr))complete("ERR COOKIE_QUERY");return;
    }
    if(op=="COOKIEGET"||op=="COOKIESET"||op=="COOKIEDELETE"||op=="COOKIECLEAR"||op=="COOKIEHAS"){
        cookieCommand(op,value);return;
    }
    if(op=="CACHEMODE"||op=="CLEARCACHE"){
        if(!networkMode||(op=="CACHEMODE"&&value!=L"0"&&value!=L"1")||
                (op=="CLEARCACHE"&&!value.empty())){complete("ERR SETTINGS");return;}
        std::wstring params=op=="CLEARCACHE"?L"{}":value==L"1"?L"{\"cacheDisabled\":true}":L"{\"cacheDisabled\":false}";
        pending=Pending::Config;deadline=GetTickCount64()+15000;
        using Handler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto cb=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [](HRESULT hr,LPCWSTR json)->HRESULT{
                if(done||pending!=Pending::Config)return S_OK;
                if(FAILED(hr)||!json)complete("ERR CACHE_POLICY");
                else complete("OK ");
                return S_OK;
            });
        if(op=="CLEARCACHE"){
            HRESULT hr=browser->CallDevToolsProtocolMethod(L"Network.clearBrowserCache",params.c_str(),cb);
            cb->Release();if(FAILED(hr))complete("ERR CACHE_POLICY");return;
        }
        cb->Release();
        auto enable=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [params](HRESULT hr,LPCWSTR)->HRESULT{
                if(done||pending!=Pending::Config)return S_OK;
                if(FAILED(hr)){complete("ERR CACHE_POLICY");return S_OK;}
                auto apply=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
                    [](HRESULT status,LPCWSTR json)->HRESULT{
                        if(done||pending!=Pending::Config)return S_OK;
                        if(FAILED(status)||!json)complete("ERR CACHE_POLICY");
                        else complete("OK ");
                        return S_OK;
                    });
                hr=browser->CallDevToolsProtocolMethod(L"Network.setCacheDisabled",params.c_str(),apply);
                apply->Release();if(FAILED(hr))complete("ERR CACHE_POLICY");return S_OK;
            });
        HRESULT hr=browser->CallDevToolsProtocolMethod(L"Network.enable",L"{}",enable);
        enable->Release();if(FAILED(hr))complete("ERR CACHE_POLICY");return;
    }
    if(op=="CHROME"){
        if(value!=L"0"&&value!=L"1"){complete("ERR SETTINGS");return;}
        chromeEvents=value==L"1";complete("OK ");return;
    }
    if(op=="INTERCEPT"){
        if(!networkMode||(value!=L"0"&&value!=L"1"&&value!=L"2")){complete("ERR SETTINGS");return;}
        interceptEnabled=value!=L"0";interceptMetadata=value==L"2";complete("OK ");return;
    }
    if(op=="BRIDGE"){configureBridge(value);return;}
    if(op=="SCRIPT"){
        if(value!=L"0"&&value!=L"1"){complete("ERR INVALID_PAYLOAD");return;}
        ICoreWebView2Settings* settings=nullptr;
        if(FAILED(browser->get_Settings(&settings))||!settings){complete("ERR SETTINGS");return;}
        HRESULT hr=settings->put_IsScriptEnabled(value==L"1");
        BOOL enabled=FALSE;
        if(SUCCEEDED(hr))hr=settings->get_IsScriptEnabled(&enabled);
        settings->Release();
        if(FAILED(hr)||enabled!=(value==L"1")){complete("ERR SETTINGS");return;}
        complete("OK ");return;
    }
    if(op=="USERAGENT"||op=="GETUSERAGENT"){
        if(!networkMode||(op=="GETUSERAGENT"&&!value.empty())){complete("ERR SETTINGS");return;}
        ICoreWebView2Settings* settings=nullptr;
        ICoreWebView2Settings2* extended=nullptr;
        HRESULT hr=browser->get_Settings(&settings);
        if(SUCCEEDED(hr)&&settings)
            hr=settings->QueryInterface(IID_ICoreWebView2Settings2,reinterpret_cast<void**>(&extended));
        else hr=E_FAIL;
        if(settings)settings->Release();
        if(FAILED(hr)||!extended){complete("ERR SETTINGS");return;}
        if(defaultUserAgent.empty()){
            LPWSTR initial=nullptr;
            hr=extended->get_UserAgent(&initial);
            if(SUCCEEDED(hr)&&initial)defaultUserAgent=initial;
            if(initial)CoTaskMemFree(initial);
            if(defaultUserAgent.empty())hr=E_FAIL;
        }
        if(SUCCEEDED(hr)&&op=="USERAGENT")
            hr=extended->put_UserAgent(value.empty()?defaultUserAgent.c_str():value.c_str());
        LPWSTR actual=nullptr;
        if(SUCCEEDED(hr))hr=extended->get_UserAgent(&actual);
        std::string hex;
        bool ok=SUCCEEDED(hr)&&encode(actual,hex);
        if(actual)CoTaskMemFree(actual);
        extended->Release();
        if(!ok)complete("ERR SETTINGS");else complete("OK "+hex);
        return;
    }
    if(op=="SOURCE"){
        if(!value.empty()){complete("ERR INVALID_PAYLOAD");return;}
        if(!loaded){complete("ERR NO_DOCUMENT");return;}
        LPWSTR source=nullptr;std::string hex;
        HRESULT hr=browser->get_Source(&source);
        bool ok=SUCCEEDED(hr)&&encode(source,hex);
        if(source)CoTaskMemFree(source);
        if(!ok)complete("ERR SOURCE_RESULT");else complete("OK "+hex);
        return;
    }
    if(op=="TITLE"){
        if(!value.empty()){complete("ERR INVALID_PAYLOAD");return;}
        if(!loaded){complete("ERR NO_DOCUMENT");return;}
        LPWSTR title=nullptr;std::string hex;
        HRESULT hr=browser->get_DocumentTitle(&title);
        bool ok=SUCCEEDED(hr)&&encode(title,hex);
        if(title)CoTaskMemFree(title);
        if(!ok)complete("ERR TITLE_RESULT");else complete("OK "+hex);
        return;
    }
    if(op=="BROWSERPID"){
        UINT32 pid=0;
        if(!networkMode||!value.empty()||FAILED(browser->get_BrowserProcessId(&pid))||!pid){complete("ERR PROCESS_ID");return;}
        std::string hex;encode(std::to_wstring(pid).c_str(),hex);complete("OK "+hex);return;
    }
    if(op=="FRAMETREE"||op=="ISOLATEDWORLD"){
        if(!loaded||autonomousNavigationId!=0||!networkMode){complete("ERR HISTORY_UNAVAILABLE");return;}
        std::wstring params=L"{}";
        if(op=="FRAMETREE"){
            if(!value.empty()){complete("ERR INVALID_PAYLOAD");return;}
        }else{
            if(value.empty()||value.size()>128||value.find_first_not_of(L"0123456789ABCDEFabcdef-_")!=std::wstring::npos){
                complete("ERR INVALID_PAYLOAD");return;
            }
            params=L"{\"frameId\":\""+value+L"\",\"worldName\":\"orbit-history\"}";
        }
        pending=Pending::Config;deadline=GetTickCount64()+10000;
        using Handler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto cb=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [](HRESULT hr,LPCWSTR json)->HRESULT{
                if(done||pending!=Pending::Config)return S_OK;
                std::string hex;
                if(FAILED(hr)||!encode(json,hex))complete("ERR HISTORY_UNAVAILABLE");
                else complete("OK "+hex);
                return S_OK;
            });
        HRESULT hr=browser->CallDevToolsProtocolMethod(op=="FRAMETREE"?L"Page.getFrameTree":L"Page.createIsolatedWorld",params.c_str(),cb);
        cb->Release();if(FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");return;
    }
    if(op=="HISTORYNEXT"){
        if(!value.empty()){complete("ERR INVALID_PAYLOAD");return;}
        sendHistoryChunk();return;
    }
    if(op=="HISTORYJSON"||op=="CLEARHISTORY"){
        if(!value.empty()){complete("ERR INVALID_PAYLOAD");return;}
        pending=Pending::Config;deadline=GetTickCount64()+10000;
        using HistoryHandler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto handler=new HistoryHandler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [op](HRESULT hr,LPCWSTR json)->HRESULT{
                if(done||pending!=Pending::Config)return S_OK;
                if(FAILED(hr)||!json){complete("ERR HISTORY_UNAVAILABLE");return S_OK;}
                if(op=="HISTORYJSON"){
                    historySnapshot=json;historyOffset=0;sendHistoryChunk();
                }else{
                    historySnapshot.clear();historyOffset=0;
                    if(autonomousNetworkDocument)historyContainsInline=false;
                    std::string hex;
                    if(!encode(json,hex))complete("ERR HISTORY_UNAVAILABLE");
                    else complete("OK "+hex);
                }
                return S_OK;
            });
        HRESULT hr=browser->CallDevToolsProtocolMethod(
            op=="HISTORYJSON"?L"Page.getNavigationHistory":L"Page.resetNavigationHistory",L"{}",handler);
        handler->Release();
        if(FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");
        return;
    }
    if(op=="HISTORYGO"){
        if(autonomousNavigationId!=0){complete("ERR HISTORY_UNAVAILABLE");return;}
        auto sep=value.find(L'\n');
        auto second=sep==std::wstring::npos?sep:value.find(L'\n',sep+1);
        if(sep==std::wstring::npos||second==std::wstring::npos){complete("ERR HISTORY_PAYLOAD");return;}
        auto id=value.substr(0,sep),kind=value.substr(sep+1,second-sep-1);
        if(id.empty()||id.size()>10||id.find_first_not_of(L"0123456789")!=std::wstring::npos||
           (kind!=L"network"&&kind!=L"opaque"&&kind!=L"base")){
            complete("ERR HISTORY_PAYLOAD");return;
        }
        if(kind==L"base"){
            auto third=value.find(L'\n',second+1);
            if(third==std::wstring::npos||!networkMode){complete("ERR HISTORY_PAYLOAD");return;}
            inlineBase=value.substr(second+1,third-second-1);inlineHtml=value.substr(third+1);
            if(!webUri(inlineBase)||inlineBase.find(L'#')!=std::wstring::npos){complete("ERR HISTORY_PAYLOAD");return;}
            inlineHistoryRestore=true;
        }else if(second+1!=value.size()||(kind==L"network"&&!networkMode)){
            complete("ERR HISTORY_PAYLOAD");return;
        }
        autonomousNetworkDocument=kind==L"network";
        historyTraversal=true;indexedHistory=true;pending=Pending::Load;
        loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        using HistoryHandler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto handler=new HistoryHandler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [](HRESULT hr,LPCWSTR)->HRESULT{
                if(!done&&pending==Pending::Load&&indexedHistory&&FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");
                return S_OK;
            });
        std::wstring params=L"{\"entryId\":"+id+L"}";
        HRESULT hr=browser->CallDevToolsProtocolMethod(L"Page.navigateToHistoryEntry",params.c_str(),handler);
        handler->Release();
        if(FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");
        return;
    }
    if(op=="HISTORY"){
        if(!networkMode||!value.empty()||historyContainsInline){complete("ERR HISTORY_UNAVAILABLE");return;}
        BOOL back=FALSE,forward=FALSE;
        if(FAILED(browser->get_CanGoBack(&back))||FAILED(browser->get_CanGoForward(&forward))){
            complete("ERR HISTORY_UNAVAILABLE");return;
        }
        std::wstring flags;
        flags+=back?L'1':L'0';flags+=forward?L'1':L'0';
        std::string hex;encode(flags.c_str(),hex);complete("OK "+hex);return;
    }
    if(op=="BACK"||op=="FORWARD"){
        if(!networkMode||!value.empty()||historyContainsInline||autonomousNavigationId!=0){
            complete("ERR HISTORY_UNAVAILABLE");return;
        }
        BOOL available=FALSE;
        HRESULT hr=op=="BACK"?browser->get_CanGoBack(&available):browser->get_CanGoForward(&available);
        if(FAILED(hr)){complete("ERR HISTORY_UNAVAILABLE");return;}
        if(!available){complete("OK 30");return;}
        historyTraversal=true;pending=Pending::Load;loadNavigationId=0;loaded=false;
        deadline=GetTickCount64()+30000;
        hr=op=="BACK"?browser->GoBack():browser->GoForward();
        if(FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");
    }else if(op=="POST"){
        auto split=value.find(L'\n');
        if(!networkMode||split==std::wstring::npos||!webUri(value.substr(0,split))){
            complete("ERR INVALID_PAYLOAD");return;
        }
        auto encoded=value.substr(split+1);
        if(encoded.size()%2){complete("ERR INVALID_PAYLOAD");return;}
        std::vector<char> body;
        for(size_t i=0;i<encoded.size();i+=2){
            if(encoded[i]>127||encoded[i+1]>127){complete("ERR INVALID_PAYLOAD");return;}
            int a=digit(static_cast<char>(encoded[i])),b=digit(static_cast<char>(encoded[i+1]));
            if(a<0||b<0){complete("ERR INVALID_PAYLOAD");return;}
            body.push_back(static_cast<char>(a*16+b));
        }
        IStream* stream=nullptr;
        HRESULT hr=CreateStreamOnHGlobal(nullptr,TRUE,&stream);
        ULONG written=0;LARGE_INTEGER start{};
        if(SUCCEEDED(hr)&&!body.empty())hr=stream->Write(body.data(),static_cast<ULONG>(body.size()),&written);
        if(SUCCEEDED(hr)&&written!=body.size())hr=E_FAIL;
        if(SUCCEEDED(hr))hr=stream->Seek(start,STREAM_SEEK_SET,nullptr);
        autonomousNetworkDocument=true;autonomousNavigationId=0;
        pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(SUCCEEDED(hr))hr=navigateWithRequest(value.substr(0,split),
            L"Content-Type: application/x-www-form-urlencoded\r\n",L"POST",stream);
        if(stream)stream->Release();
        if(FAILED(hr))complete("ERR LOAD_FAILED");
    }else if(op=="RELOADINLINE"){
        auto sep=value.find(L'\n');
        if(!networkMode||!loaded||sep==std::wstring::npos){complete("ERR RELOAD_UNAVAILABLE");return;}
        inlineBase=value.substr(0,sep);inlineHtml=value.substr(sep+1);
        if(!webUri(inlineBase)||inlineBase.find(L'#')!=std::wstring::npos){complete("ERR RELOAD_UNAVAILABLE");return;}
        LPWSTR source=nullptr;
        HRESULT hr=browser->get_Source(&source);
        bool same=SUCCEEDED(hr)&&source&&inlineBase==source;
        if(source)CoTaskMemFree(source);
        if(!same){complete("ERR RELOAD_UNAVAILABLE");return;}
        autonomousNetworkDocument=false;pending=Pending::Load;loadNavigationId=0;autonomousNavigationId=0;
        loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(browser->Reload()))complete("ERR LOAD_FAILED");
    }else if(op=="RELOAD"){
        LPWSTR source=nullptr;
        HRESULT sourceHr=browser->get_Source(&source);
        bool opaque=SUCCEEDED(sourceHr)&&source&&(std::wstring(source).rfind(L"data:",0)==0||std::wstring(source)==L"about:blank");
        if(source)CoTaskMemFree(source);
        if(!value.empty()||!loaded||(!autonomousNetworkDocument&&!opaque)){
            complete("ERR RELOAD_UNAVAILABLE");return;
        }
        pending=Pending::Load;loadNavigationId=0;autonomousNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(browser->Reload()))complete("ERR LOAD_FAILED");
    }else if(op=="NAVHEADERS"){
        auto split=value.find(L'\n');
        if(!networkMode||split==std::wstring::npos||!webUri(value.substr(0,split))){
            complete("ERR INVALID_PAYLOAD");return;
        }
        autonomousNetworkDocument=true;autonomousNavigationId=0;
        pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(navigateWithRequest(value.substr(0,split),value.substr(split+1),L"GET",nullptr)))complete("ERR LOAD_FAILED");
    }else if(op=="PUSHBASE"){
        auto first=value.find(L'\n'),second=first==std::wstring::npos?first:value.find(L'\n',first+1);
        if(!networkMode||!loaded||autonomousNavigationId!=0||second==std::wstring::npos){complete("ERR HISTORY_UNAVAILABLE");return;}
        auto contextId=value.substr(0,first);
        auto base=value.substr(first+1,second-first-1);
        if(contextId.empty()||contextId.size()>10||contextId.find_first_not_of(L"0123456789")!=std::wstring::npos||
           !webUri(base)||base.find(L'#')!=std::wstring::npos){complete("ERR INVALID_PAYLOAD");return;}
        LPWSTR source=nullptr;
        HRESULT hr=browser->get_Source(&source);
        bool same=SUCCEEDED(hr)&&source&&base==source;
        if(source)CoTaskMemFree(source);
        if(!same){complete("ERR HISTORY_UNAVAILABLE");return;}
        inlineBase=base;inlineHtml=value.substr(second+1);inlineServed=false;
        historyContainsInline=true;autonomousNetworkDocument=false;
        pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        using Handler=Callback<ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,HRESULT,LPCWSTR>;
        auto cb=new Handler(IID_ICoreWebView2CallDevToolsProtocolMethodCompletedHandler,
            [tag=loadTag](HRESULT status,LPCWSTR json)->HRESULT{
                if(done||pending!=Pending::Load||loadTag!=tag)return S_OK;
                if(FAILED(status)||!json||std::wstring(json).find(L"\"exceptionDetails\"")!=std::wstring::npos)
                    complete("ERR HISTORY_UNAVAILABLE");
                return S_OK;
            });
        // Execute only the fixed navigation operation in an isolated world.
        // No arbitrary CDP or caller-provided script enters this command.
        std::wstring params=L"{\"expression\":\"navigation.navigate(location.href,{history:'push'});void 0\",\"contextId\":"+contextId+L"}";
        hr=browser->CallDevToolsProtocolMethod(L"Runtime.evaluate",params.c_str(),cb);
        cb->Release();if(FAILED(hr))complete("ERR HISTORY_UNAVAILABLE");
    }else if(op=="LOADBASE"){
        historyContainsInline=true;
        autonomousNetworkDocument=false;autonomousNavigationId=0;
        auto separator=value.find(L'\n');
        if(!networkMode||separator==std::wstring::npos){complete("ERR NAVIGATION_POLICY");return;}
        inlineBase=value.substr(0,separator);
        inlineHtml=value.substr(separator+1);
        if(!webUri(inlineBase)||inlineBase.find(L'#')!=std::wstring::npos){complete("ERR INVALID_PAYLOAD");return;}
        inlineServed=false;pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(browser->Navigate(inlineBase.c_str())))complete("ERR LOAD_FAILED");
    }else if(op=="NAVIGATE"){
        if(!networkMode||!webUri(value)){complete("ERR NAVIGATION_POLICY");return;}
        autonomousNetworkDocument=true;autonomousNavigationId=0;
        pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(browser->Navigate(value.c_str())))complete("ERR LOAD_FAILED");
    }else if(op=="LOAD"){
        historyContainsInline=true;
        autonomousNetworkDocument=false;autonomousNavigationId=0;
        pending=Pending::Load;loadNavigationId=0;loaded=false;deadline=GetTickCount64()+30000;
        if(FAILED(browser->NavigateToString(value.c_str())))complete("ERR LOAD_FAILED");
    }else if(op=="EVAL"){
        if(!loaded){complete("ERR NO_DOCUMENT");return;}
        pending=Pending::Eval;deadline=GetTickCount64()+15000;
        auto handler=new ScriptHandler(IID_ICoreWebView2ExecuteScriptCompletedHandler,
            [](HRESULT hr,LPCWSTR value)->HRESULT{
                if(done||pending!=Pending::Eval)return S_OK;
                std::string hex;
                if(FAILED(hr)||!encode(value,hex))complete("ERR SCRIPT_RESULT");
                else complete("OK "+hex);
                return S_OK;
            });
        HRESULT hr=browser->ExecuteScript(value.c_str(),handler);handler->Release();
        if(FAILED(hr))complete("ERR SCRIPT_FAILED");
    }else complete("ERR INVALID_COMMAND");
}
static void poll(){
    if(done)return;
    if(deadline&&GetTickCount64()>=deadline){stop(1,"ERR DEADLINE");return;}
    for(auto it=resources.begin();it!=resources.end();){
        if(GetTickCount64()<it->second.deadline){++it;continue;}
        auto tag=it->first;
        auto item=it->second;it=resources.erase(it);
        if(FAILED(failResource(item,504,L"Resource interception timed out")))stop(1,"ERR RESOURCE_DEADLINE");
        finishResource(item);
        send("RESOURCE_CANCEL "+tag);
        if(done)return;
    }
    if(!ready)return;
    if(!readPipe()){stop(0);return;}
    for(auto it=deferred.begin();it!=deferred.end();++it){
        if(it->rfind("RESOURCE_RETURN ",0)==0||it->rfind("STOP ",0)==0){
            std::string line=std::move(*it);deferred.erase(it);
            if(!resourceReply(line))command(line);
            return;
        }
    }
    std::string line;
    if(takeLine(line)){
        if(resourceReply(line))return;
        if(line.rfind("STOP ",0)==0){command(line);return;}
        if(!deferred.empty()){deferred.push_back(std::move(line));}
        else {command(line);return;}
    }
    if(!deferred.empty()&&pending==Pending::None){
        line=std::move(deferred.front());deferred.erase(deferred.begin());command(line);
    }
}
static LRESULT CALLBACK WindowProc(HWND h,UINT m,WPARAM w,LPARAM l){
    if(m==WM_TIMER){poll();return 0;}
    return DefWindowProcW(h,m,w,l);
}
template<class Handler,class Action,class Add,class Remove>
static bool listen(REFIID iid,Action action,Add add,Remove remove){
    auto handler=new Handler(iid,action);
    EventRegistrationToken token{};
    HRESULT hr=add(handler,&token);handler->Release();
    if(!check(hr,"ERR EVENT_REGISTRATION"))return false;
    unregisters.push_back([remove,token](){remove(token);});
    return true;
}
static HRESULT serveInlineDocument(ICoreWebView2WebResourceRequestedEventArgs* args){
    int size=WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,inlineHtml.c_str(),-1,nullptr,0,nullptr,nullptr);
    if(size<=0)return E_FAIL;
    std::vector<char> bytes(size);
    if(WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,inlineHtml.c_str(),-1,bytes.data(),size,nullptr,nullptr)!=size)return E_FAIL;
    IStream* stream=nullptr;
    HRESULT hr=CreateStreamOnHGlobal(nullptr,TRUE,&stream);
    if(FAILED(hr)||!stream)return E_FAIL;
    ULONG written=0;
    hr=stream->Write(bytes.data(),static_cast<ULONG>(size-1),&written);
    LARGE_INTEGER start{};
    if(SUCCEEDED(hr)&&written==static_cast<ULONG>(size-1))hr=stream->Seek(start,STREAM_SEEK_SET,nullptr);
    else hr=E_FAIL;
    ICoreWebView2WebResourceResponse* response=nullptr;
    if(SUCCEEDED(hr))hr=environment->CreateWebResourceResponse(stream,200,L"OK",
        L"Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n", &response);
    stream->Release();
    if(FAILED(hr)||!response)return E_FAIL;
    hr=args->put_Response(response);response->Release();
    if(SUCCEEDED(hr))inlineServed=true;
    return hr;
}

static bool configure(){
    ICoreWebView2Settings* settings=nullptr;
    if(!check(browser->get_Settings(&settings),"ERR SETTINGS")||!settings)return false;
    bool ok=SUCCEEDED(settings->put_AreHostObjectsAllowed(FALSE))&&
            SUCCEEDED(settings->put_IsWebMessageEnabled(FALSE))&&
            SUCCEEDED(settings->put_AreDevToolsEnabled(FALSE))&&
            SUCCEEDED(settings->put_AreDefaultScriptDialogsEnabled(FALSE))&&
            SUCCEEDED(settings->put_IsScriptEnabled(TRUE));
    BOOL hosts=TRUE,messages=TRUE;
    ok=ok&&SUCCEEDED(settings->get_AreHostObjectsAllowed(&hosts))&&SUCCEEDED(settings->get_IsWebMessageEnabled(&messages));
    settings->Release();
    if(!ok||hosts||messages){stop(1,"ERR UNSAFE_SETTINGS");return false;}
    auto cancelNavigation=[](ICoreWebView2*,ICoreWebView2NavigationStartingEventArgs* args)->HRESULT{
        LPWSTR raw=nullptr;bool allowed=false;std::wstring uri;
        if(SUCCEEDED(args->get_Uri(&raw))&&raw){uri=raw;CoTaskMemFree(raw);allowed=uri==L"about:blank"||uri.rfind(L"data:",0)==0||(networkMode&&webUri(uri));}
        UINT64 id=0;
        if(FAILED(args->get_NavigationId(&id))||!allowed){args->put_Cancel(TRUE);return S_OK;}
        if((pending==Pending::Load&&(loadNavigationId==0||loadNavigationId==id))||
           (networkMode&&webUri(uri)&&(loaded||autonomousNavigationId!=0)&&(pending==Pending::None||pending==Pending::Eval))){
            topRequestUri=uri;topRequestMethod.clear();topRequestRedirect=FALSE;topRequestGesture=FALSE;
            args->get_IsRedirected(&topRequestRedirect);args->get_IsUserInitiated(&topRequestGesture);
        }
        if(pending==Pending::Load){
            if(loadNavigationId!=0&&loadNavigationId!=id)args->put_Cancel(TRUE);
            else {
                if(historyTraversal&&!indexedHistory&&loadNavigationId==0)navigationEvent("START",uri);
                loadNavigationId=id;
                if(loadCancelled)args->put_Cancel(TRUE);
            }
            return S_OK;
        }
        // Autonomous top-level HTTP navigation from an established document.
        // Initial WebView internal navigation and offline fixture policy stay unchanged.
        if(networkMode&&webUri(uri)&&(loaded||autonomousNavigationId!=0)&&
                (pending==Pending::None||pending==Pending::Eval)){
            if(autonomousNavigationId!=id){
                priorAutonomousNetworkDocument=autonomousNetworkDocument;
                autonomousNavigationId=id;autonomousNetworkDocument=true;loaded=false;autonomousCancelled=false;
                navigationEvent("START",uri);
            }
        }else args->put_Cancel(TRUE);
        return S_OK;
    };
    if(!listen<StartHandler>(IID_ICoreWebView2NavigationStartingEventHandler,cancelNavigation,
        [](auto h,auto t){return browser->add_NavigationStarting(h,t);},
        [](auto t){browser->remove_NavigationStarting(t);}))return false;
    if(!listen<StartHandler>(IID_ICoreWebView2NavigationStartingEventHandler,
        [](ICoreWebView2*,ICoreWebView2NavigationStartingEventArgs* args)->HRESULT{
            LPWSTR raw=nullptr;bool allowed=false;
            if(networkMode&&SUCCEEDED(args->get_Uri(&raw))&&raw){
                std::wstring uri(raw);allowed=webUri(uri)||uri==L"about:blank"||uri.rfind(L"data:",0)==0||uri.rfind(L"blob:",0)==0;
            }
            if(raw)CoTaskMemFree(raw);
            if(!allowed)args->put_Cancel(TRUE);
            return S_OK;
        },
        [](auto h,auto t){return browser->add_FrameNavigationStarting(h,t);},
        [](auto t){browser->remove_FrameNavigationStarting(t);}))return false;
    ICoreWebView2_22* modern=nullptr;
    if(!check(browser->QueryInterface(IID_ICoreWebView2_22,reinterpret_cast<void**>(&modern)),"ERR RESOURCE_API"))return false;
    HRESULT filter=modern->AddWebResourceRequestedFilterWithRequestSourceKinds(L"*",COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL,COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL);
    modern->Release();
    if(!check(filter,"ERR RESOURCE_FILTER"))return false;
    if(!listen<ResourceHandler>(IID_ICoreWebView2WebResourceRequestedEventHandler,
        [](ICoreWebView2*,ICoreWebView2WebResourceRequestedEventArgs* args)->HRESULT{
            ICoreWebView2WebResourceRequest* request=nullptr;bool allowed=false;std::wstring resourceUri;
            if(SUCCEEDED(args->get_Request(&request))&&request){
                LPWSTR raw=nullptr;
                if(SUCCEEDED(request->get_Uri(&raw))&&raw){
                    std::wstring uri(raw);resourceUri=uri;CoTaskMemFree(raw);
                    if(uri==topRequestUri&&(pending==Pending::Load||autonomousNavigationId!=0)){
                        COREWEBVIEW2_WEB_RESOURCE_CONTEXT context=COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL;
                        if(SUCCEEDED(args->get_ResourceContext(&context))&&context==COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT){
                            LPWSTR method=nullptr;
                            if(SUCCEEDED(request->get_Method(&method))&&method)topRequestMethod=method;
                            if(method)CoTaskMemFree(method);
                        }
                    }
                    allowed=uri.rfind(L"about:",0)==0||uri.rfind(L"data:",0)==0||(networkMode&&(webUri(uri)||uri.rfind(L"blob:",0)==0));
                    if(pending==Pending::Load&&!inlineBase.empty()&&!inlineServed){
                        COREWEBVIEW2_WEB_RESOURCE_CONTEXT context=COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL;
                        if(FAILED(args->get_ResourceContext(&context))){request->Release();stop(1,"ERR INLINE_CONTEXT");return E_FAIL;}
                        if(context==COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT){
                            LPWSTR method=nullptr;
                            bool get=SUCCEEDED(request->get_Method(&method))&&method&&std::wstring(method)==L"GET";
                            if(method)CoTaskMemFree(method);
                            if(uri==inlineBase&&get&&loadNavigationId!=0){
                                request->Release();
                                HRESULT hr=serveInlineDocument(args);
                                if(FAILED(hr))stop(1,"ERR INLINE_RESPONSE");
                                return hr;
                            }
                            // Do not silently fall back to fetching the requested
                            // document from the network if URL matching fails.
                            allowed=false;
                        }
                    }
                }
                request->Release();
            }
            if(allowed&&networkMode&&interceptEnabled&&webUri(resourceUri)){
                HRESULT hr=deferResource(args,resourceUri);
                if(FAILED(hr))stop(1,"ERR RESOURCE_INTERCEPTION");
                return hr;
            }
            if(!allowed){
                ICoreWebView2WebResourceResponse* response=nullptr;
                if(FAILED(environment->CreateWebResourceResponse(nullptr,403,L"Blocked",L"",&response))||!response){stop(1,"ERR RESOURCE_POLICY");return E_FAIL;}
                HRESULT hr=args->put_Response(response);response->Release();
                if(FAILED(hr)){stop(1,"ERR RESOURCE_POLICY");return hr;}
            }
            return S_OK;
        },[](auto h,auto t){return browser->add_WebResourceRequested(h,t);},
        [](auto t){browser->remove_WebResourceRequested(t);}))return false;
    if(!listen<PermissionHandler>(IID_ICoreWebView2PermissionRequestedEventHandler,
        [](ICoreWebView2*,ICoreWebView2PermissionRequestedEventArgs* args)->HRESULT{return args->put_State(COREWEBVIEW2_PERMISSION_STATE_DENY);},
        [](auto h,auto t){return browser->add_PermissionRequested(h,t);},
        [](auto t){browser->remove_PermissionRequested(t);}))return false;
    if(!listen<WindowHandler>(IID_ICoreWebView2NewWindowRequestedEventHandler,
        [](ICoreWebView2*,ICoreWebView2NewWindowRequestedEventArgs* args)->HRESULT{return args->put_Handled(TRUE);},
        [](auto h,auto t){return browser->add_NewWindowRequested(h,t);},
        [](auto t){browser->remove_NewWindowRequested(t);}))return false;
    // Block external URI hand-off even when a navigation would otherwise show
    // a native confirmation prompt. No third-party scheme launch is supported.
    ICoreWebView2_18* v18=nullptr;
    if(!check(browser->QueryInterface(IID_ICoreWebView2_18,reinterpret_cast<void**>(&v18)),"ERR URI_POLICY_API"))return false;
    using UriHandler=Callback<ICoreWebView2LaunchingExternalUriSchemeEventHandler,ICoreWebView2*,ICoreWebView2LaunchingExternalUriSchemeEventArgs*>;
    auto uriHandler=new UriHandler(IID_ICoreWebView2LaunchingExternalUriSchemeEventHandler,
        [](ICoreWebView2*,ICoreWebView2LaunchingExternalUriSchemeEventArgs* args)->HRESULT{return args->put_Cancel(TRUE);});
    EventRegistrationToken ut{};HRESULT uh=v18->add_LaunchingExternalUriScheme(uriHandler,&ut);uriHandler->Release();
    if(FAILED(uh)){v18->Release();stop(1,"ERR URI_POLICY");return false;}
    unregisters.push_back([v18,ut](){v18->remove_LaunchingExternalUriScheme(ut);v18->Release();});
    ICoreWebView2_4* v4=nullptr;
    if(!check(browser->QueryInterface(IID_ICoreWebView2_4,reinterpret_cast<void**>(&v4)),"ERR DOWNLOAD_API"))return false;
    auto download=new DownloadHandler(IID_ICoreWebView2DownloadStartingEventHandler,
        [](ICoreWebView2*,ICoreWebView2DownloadStartingEventArgs* args)->HRESULT{return args->put_Cancel(TRUE);});
    EventRegistrationToken dt{};HRESULT dh=v4->add_DownloadStarting(download,&dt);download->Release();
    if(FAILED(dh)){v4->Release();stop(1,"ERR DOWNLOAD_POLICY");return false;}
    unregisters.push_back([v4,dt](){v4->remove_DownloadStarting(dt);v4->Release();});
    if(!listen<FailureHandler>(IID_ICoreWebView2ProcessFailedEventHandler,
        [](ICoreWebView2*,ICoreWebView2ProcessFailedEventArgs*)->HRESULT{stop(1,"ERR BROWSER_PROCESS_FAILED");return S_OK;},
        [](auto h,auto t){return browser->add_ProcessFailed(h,t);},
        [](auto t){browser->remove_ProcessFailed(t);}))return false;
    using SourceHandler=Callback<ICoreWebView2SourceChangedEventHandler,ICoreWebView2*,ICoreWebView2SourceChangedEventArgs*>;
    if(!listen<SourceHandler>(IID_ICoreWebView2SourceChangedEventHandler,
        [](ICoreWebView2*,ICoreWebView2SourceChangedEventArgs* args)->HRESULT{
            BOOL newDocument=TRUE;
            if(FAILED(args->get_IsNewDocument(&newDocument))||newDocument)return S_OK;
            if(indexedHistory&&pending==Pending::Load&&!loadNavigationId){
                if(loadCancelled){loaded=false;complete("ERR NAVIGATION_CANCELLED");}
                else{loaded=true;complete("OK 31");}
            }else if(loaded&&pending!=Pending::Load&&autonomousNavigationId==0){
                LPWSTR source=nullptr;
                if(SUCCEEDED(browser->get_Source(&source))&&source)navigationEvent("SOURCE",source);
                if(source)CoTaskMemFree(source);
            }
            return S_OK;
        },[](auto h,auto t){return browser->add_SourceChanged(h,t);},
        [](auto t){browser->remove_SourceChanged(t);}))return false;
    using TitleHandler=Callback<ICoreWebView2DocumentTitleChangedEventHandler,ICoreWebView2*,IUnknown*>;
    if(!listen<TitleHandler>(IID_ICoreWebView2DocumentTitleChangedEventHandler,
        [](ICoreWebView2*,IUnknown*)->HRESULT{
            if(!chromeEvents||!loaded||pending==Pending::Load||autonomousNavigationId!=0)return S_OK;
            LPWSTR source=nullptr,title=nullptr;
            if(SUCCEEDED(browser->get_Source(&source))&&source&&
               SUCCEEDED(browser->get_DocumentTitle(&title))&&title)navigationEvent("TITLE",source,title);
            if(source)CoTaskMemFree(source);if(title)CoTaskMemFree(title);
            return S_OK;
        },[](auto h,auto t){return browser->add_DocumentTitleChanged(h,t);},
        [](auto t){browser->remove_DocumentTitleChanged(t);}))return false;
    if(!listen<NavHandler>(IID_ICoreWebView2NavigationCompletedEventHandler,
        [](ICoreWebView2*,ICoreWebView2NavigationCompletedEventArgs* args)->HRESULT{
            if(done)return S_OK;
            UINT64 id=0;if(FAILED(args->get_NavigationId(&id)))return S_OK;
            if(overriddenNavigationId==id&&id!=0){
                overriddenNavigationId=0;
                if(autonomousNavigationId==id){
                    autonomousNavigationId=0;autonomousCancelled=false;loaded=true;
                    autonomousNetworkDocument=priorAutonomousNetworkDocument;
                    navigationEvent("OVERRIDDEN",L"");return S_OK;
                }
                if(pending==Pending::Load&&loadNavigationId==id){
                    loaded=false;complete("ERR NAVIGATION_CANCELLED");return S_OK;
                }
            }
            if(autonomousNavigationId!=0&&id==autonomousNavigationId){
                autonomousNavigationId=0;
                if(autonomousCancelled){autonomousCancelled=false;loaded=false;navigationEvent("CANCELLED",L"");return S_OK;}
                BOOL success=FALSE;
                LPWSTR source=nullptr,title=nullptr;
                bool ok=SUCCEEDED(args->get_IsSuccess(&success))&&success&&
                    SUCCEEDED(browser->get_Source(&source))&&source&&
                    SUCCEEDED(browser->get_DocumentTitle(&title))&&title;
                loaded=ok;
                if(ok)navigationEvent("FINISH",source,title);
                else {
                    COREWEBVIEW2_WEB_ERROR_STATUS error=COREWEBVIEW2_WEB_ERROR_STATUS_UNKNOWN;
                    args->get_WebErrorStatus(&error);
                    navigationEvent("ERROR",topRequestUri,std::to_wstring(static_cast<int>(error))+L"\n"+topRequestMethod+
                        L"\n"+(topRequestRedirect?L"1":L"0")+(topRequestGesture?L"1":L"0"));
                }
                if(source)CoTaskMemFree(source);if(title)CoTaskMemFree(title);
                return S_OK;
            }
            if(pending!=Pending::Load||!loadNavigationId||id!=loadNavigationId)return S_OK;
            if(loadCancelled){loaded=false;complete("ERR NAVIGATION_CANCELLED");return S_OK;}
            BOOL success=FALSE;if(FAILED(args->get_IsSuccess(&success))||!success){
                COREWEBVIEW2_WEB_ERROR_STATUS error=COREWEBVIEW2_WEB_ERROR_STATUS_UNKNOWN;
                args->get_WebErrorStatus(&error);
                navigationEvent("LOADERROR",topRequestUri,std::to_wstring(static_cast<int>(error))+L"\n"+topRequestMethod+
                    L"\n"+(topRequestRedirect?L"1":L"0")+(topRequestGesture?L"1":L"0"));
                complete("ERR NAVIGATION_FAILED");return S_OK;
            }
            if(!inlineBase.empty()&&!inlineServed&&!inlineHistoryRestore){complete("ERR INLINE_NOT_SERVED");return S_OK;}
            loaded=true;complete(historyTraversal?"OK 31":"OK ");return S_OK;
        },[](auto h,auto t){return browser->add_NavigationCompleted(h,t);},
        [](auto t){browser->remove_NavigationCompleted(t);}))return false;
    return true;
}
// Orbit's player-control WebView sets process-wide arguments for its own
// local UI. A separate plugin browser must never inherit those arguments,
// nor an environment override of its explicitly assigned profile/runtime.
static bool clearPluginBrowserOverrides(){
    const wchar_t* names[]={
        L"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS",L"WEBVIEW2_USER_DATA_FOLDER",
        L"WEBVIEW2_BROWSER_EXECUTABLE_FOLDER",L"WEBVIEW2_RELEASE_CHANNEL_PREFERENCE",
        L"WEBVIEW2_CHANNEL_SEARCH_KIND",L"WEBVIEW2_RELEASE_CHANNELS",
        L"WEBVIEW2_WAIT_FOR_SCRIPT_DEBUGGER",L"WEBVIEW2_PIPE_FOR_SCRIPT_DEBUGGER"
    };
    for(auto name:names){
        SetLastError(ERROR_SUCCESS);
        DWORD size=GetEnvironmentVariableW(name,nullptr,0);
        if(!size&&GetLastError()==ERROR_ENVVAR_NOT_FOUND)continue;
        if(!SetEnvironmentVariableW(name,nullptr))return false;
    }
    return true;
}
static bool verifyProfile(ICoreWebView2Environment* env,const std::wstring& expected){
    ICoreWebView2Environment7* e7=nullptr;
    if(FAILED(env->QueryInterface(IID_ICoreWebView2Environment7,reinterpret_cast<void**>(&e7)))||!e7)return false;
    LPWSTR actual=nullptr;
    HRESULT hr=e7->get_UserDataFolder(&actual);
    e7->Release();
    auto canonical=[](const wchar_t* path)->std::wstring{
        if(!path||!*path)return {};
        DWORD n=GetFullPathNameW(path,0,nullptr,nullptr);
        if(!n)return {};
        std::wstring s(n,L'\0');
        DWORD got=GetFullPathNameW(path,n,s.data(),nullptr);
        if(!got||got>=n)return {};
        s.resize(got);
        while(s.size()>3&&(s.back()==L'\\'||s.back()==L'/'))s.pop_back();
        return s;
    };
    auto want=canonical(expected.c_str()),got=canonical(actual);
    if(actual)CoTaskMemFree(actual);
    return SUCCEEDED(hr)&&!want.empty()&&!got.empty()&&
        CompareStringOrdinal(want.c_str(),-1,got.c_str(),-1,TRUE)==CSTR_EQUAL;
}
int main(int argc,char** argv){
    // Explicit host development mode. The default offline fixture is unchanged.
    std::wstring sharedProfile;
    if(argc==2&&std::string(argv[1])=="--network")networkMode=true;
    else if(argc==4&&std::string(argv[1])=="--network"&&std::string(argv[2])=="--profile-hex"){
        BOOL inJob=FALSE;
        if(!IsProcessInJob(GetCurrentProcess(),nullptr,&inJob)||!inJob||!decode(argv[3],sharedProfile)||sharedProfile.empty())return 2;
        networkMode=true;
    }else if(argc!=1)return 2;
    if(GetFileType(GetStdHandle(STD_INPUT_HANDLE))!=FILE_TYPE_PIPE)return 2;
    if(!clearPluginBrowserOverrides()){send("ERR BROWSER_ENVIRONMENT");return 1;}
    if(FAILED(CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED)))return 1;
    WNDCLASSW wc{};wc.lpfnWndProc=WindowProc;wc.hInstance=GetModuleHandleW(nullptr);wc.lpszClassName=L"OrbitInlineBrowserHost";
    RegisterClassW(&wc);
    host=CreateWindowExW(0,wc.lpszClassName,L"",WS_OVERLAPPEDWINDOW,0,0,320,240,nullptr,nullptr,wc.hInstance,nullptr);
    if(!host){CoUninitialize();return 1;}
    wchar_t folder[MAX_PATH];DWORD n=GetCurrentDirectoryW(MAX_PATH,folder);
    if(!n||n>=MAX_PATH){DestroyWindow(host);CoUninitialize();return 1;}
    std::wstring profile=sharedProfile.empty()?std::wstring(folder)+L"\\browser-profile":sharedProfile;
    std::wstring dll=std::wstring(folder)+L"\\WebView2Loader.dll";
    HMODULE loader=LoadLibraryW(dll.c_str());
    auto create=loader?reinterpret_cast<CreateEnv>(GetProcAddress(loader,"CreateCoreWebView2EnvironmentWithOptions")):nullptr;
    if(!create){send("ERR LOADER");if(loader)FreeLibrary(loader);DestroyWindow(host);CoUninitialize();return 1;}
    deadline=GetTickCount64()+30000;
    SetTimer(host,1,20,nullptr);
    auto envHandler=new EnvHandler(IID_ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,
        [profile](HRESULT hr,ICoreWebView2Environment* env)->HRESULT{
            if(done)return S_OK;
            if(!check(hr,"ERR ENVIRONMENT")||!env){stop(1,"ERR ENVIRONMENT");return S_OK;}
            if(!verifyProfile(env,profile)){stop(1,"ERR PROFILE_OVERRIDE");return S_OK;}
            environment=env;environment->AddRef();
            auto ctrl=new CtrlHandler(IID_ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,
                [](HRESULT hr,ICoreWebView2Controller* created)->HRESULT{
                    if(done)return S_OK;
                    if(!check(hr,"ERR CONTROLLER")||!created){stop(1,"ERR CONTROLLER");return S_OK;}
                    controller=created;controller->AddRef();
                    RECT bounds{0,0,320,240};controller->put_Bounds(bounds);controller->put_IsVisible(FALSE);
                    if(!check(controller->get_CoreWebView2(&browser),"ERR WEBVIEW")||!browser){stop(1,"ERR WEBVIEW");return S_OK;}
                    if(configure()){ready=true;deadline=0;send("READY");}
                    return S_OK;
                });
            check(env->CreateCoreWebView2Controller(host,ctrl),"ERR CREATE_CONTROLLER");ctrl->Release();return S_OK;
        });
    check(create(nullptr,profile.c_str(),nullptr,envHandler),"ERR CREATE_ENVIRONMENT");envHandler->Release();
    MSG msg{};while(!done&&GetMessageW(&msg,nullptr,0,0)>0){TranslateMessage(&msg);DispatchMessageW(&msg);}
    KillTimer(host,1);
    releaseResources();
    for(auto it=unregisters.rbegin();it!=unregisters.rend();++it)(*it)();
    if(browser)browser->Release();
    if(controller){controller->Close();controller->Release();}
    if(environment)environment->Release();
    DestroyWindow(host);FreeLibrary(loader);CoUninitialize();return result;
}
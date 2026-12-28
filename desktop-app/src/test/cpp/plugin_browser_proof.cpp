#include <windows.h>
#include <objbase.h>
#include <initguid.h>
#include <WebView2.h>
#include <functional>
#include <iostream>
#include <string>
#include <atomic>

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

using EnvHandler=Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,HRESULT,ICoreWebView2Environment*>;
using CtrlHandler=Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,HRESULT,ICoreWebView2Controller*>;
using NavHandler=Callback<ICoreWebView2NavigationCompletedEventHandler,ICoreWebView2*,ICoreWebView2NavigationCompletedEventArgs*>;
using StartHandler=Callback<ICoreWebView2NavigationStartingEventHandler,ICoreWebView2*,ICoreWebView2NavigationStartingEventArgs*>;
using ScriptHandler=Callback<ICoreWebView2ExecuteScriptCompletedHandler,HRESULT,LPCWSTR>;
using ResourceHandler=Callback<ICoreWebView2WebResourceRequestedEventHandler,ICoreWebView2*,ICoreWebView2WebResourceRequestedEventArgs*>;
using CreateEnv=HRESULT (STDAPICALLTYPE*)(PCWSTR,PCWSTR,ICoreWebView2EnvironmentOptions*,ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler*);

static ICoreWebView2Controller* controller=nullptr;
static ICoreWebView2Environment* environment=nullptr;
static ICoreWebView2* browser=nullptr;
static HWND host=nullptr;
static int result=1;
static bool completed=false;
static EventRegistrationToken navToken{},startToken{},resourceToken{};
static bool navAdded=false,startAdded=false,resourceAdded=false;
static void finish(int code,const char* message){
    if(completed)return;completed=true;result=code;
    std::cout<<message<<std::endl;PostQuitMessage(code);
}
static bool good(HRESULT hr,const char* message){
    if(SUCCEEDED(hr))return true;
    std::cout<<message<<" HRESULT=0x"<<std::hex<<static_cast<unsigned long>(hr)<<std::endl;
    finish(1,"BROWSER_PROOF_FAILED");return false;
}
static LRESULT CALLBACK WindowProc(HWND h,UINT m,WPARAM w,LPARAM l){
    if(m==WM_TIMER){finish(1,"BROWSER_PROOF_TIMEOUT");return 0;}
    return DefWindowProcW(h,m,w,l);
}

int main(){
    if(FAILED(CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED)))return 1;
    WNDCLASSW wc{};wc.lpfnWndProc=WindowProc;wc.hInstance=GetModuleHandleW(nullptr);wc.lpszClassName=L"OrbitIsolatedBrowserProof";
    RegisterClassW(&wc);
    host=CreateWindowExW(0,wc.lpszClassName,L"",WS_OVERLAPPEDWINDOW,0,0,320,240,nullptr,nullptr,wc.hInstance,nullptr);
    if(!host){CoUninitialize();return 1;}
    wchar_t folder[MAX_PATH];GetCurrentDirectoryW(MAX_PATH,folder);
    std::wstring profile=std::wstring(folder)+L"\\isolated-profile";
    std::wstring dll=std::wstring(folder)+L"\\WebView2Loader.dll";
    HMODULE loader=LoadLibraryW(dll.c_str());
    if(!loader){std::cout<<"LOADER_FAILED"<<std::endl;DestroyWindow(host);CoUninitialize();return 1;}
    auto create=reinterpret_cast<CreateEnv>(GetProcAddress(loader,"CreateCoreWebView2EnvironmentWithOptions"));
    if(!create){FreeLibrary(loader);DestroyWindow(host);CoUninitialize();return 1;}
    SetTimer(host,1,35000,nullptr);
    auto envHandler=new EnvHandler(IID_ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,
        [](HRESULT hr,ICoreWebView2Environment* env)->HRESULT{
            if(!good(hr,"ENVIRONMENT")||!env){finish(1,"ENVIRONMENT_MISSING");return S_OK;}
            environment=env;environment->AddRef();
            auto ctrl=new CtrlHandler(IID_ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,
                [](HRESULT hr,ICoreWebView2Controller* created)->HRESULT{
                    if(!good(hr,"CONTROLLER")||!created){finish(1,"CONTROLLER_MISSING");return S_OK;}
                    controller=created;controller->AddRef();
                    RECT bounds{0,0,320,240};controller->put_Bounds(bounds);controller->put_IsVisible(FALSE);
                    if(!good(controller->get_CoreWebView2(&browser),"WEBVIEW")||!browser)return S_OK;
                    ICoreWebView2Settings* settings=nullptr;
                    if(!good(browser->get_Settings(&settings),"SETTINGS")||!settings)return S_OK;
                    bool ok=good(settings->put_AreHostObjectsAllowed(FALSE),"HOST_OBJECTS") &&
                            good(settings->put_IsWebMessageEnabled(FALSE),"WEB_MESSAGE") &&
                            good(settings->put_AreDevToolsEnabled(FALSE),"DEVTOOLS") &&
                            good(settings->put_AreDefaultScriptDialogsEnabled(FALSE),"DIALOGS") &&
                            good(settings->put_IsScriptEnabled(TRUE),"SCRIPT");
                    BOOL hosts=TRUE,messages=TRUE;
                    settings->get_AreHostObjectsAllowed(&hosts);settings->get_IsWebMessageEnabled(&messages);
                    settings->Release();
                    if(!ok||hosts||messages){finish(1,"UNSAFE_SETTINGS");return S_OK;}
                    std::cout<<"HOST_BRIDGE_DISABLED_OK"<<std::endl;
                    auto start=new StartHandler(IID_ICoreWebView2NavigationStartingEventHandler,
                        [](ICoreWebView2*,ICoreWebView2NavigationStartingEventArgs* args)->HRESULT{
                            LPWSTR raw=nullptr;if(SUCCEEDED(args->get_Uri(&raw))&&raw){
                                std::wstring uri(raw);CoTaskMemFree(raw);
                                if(uri!=L"about:blank"&&uri.rfind(L"data:",0)!=0)args->put_Cancel(TRUE);
                            }return S_OK;
                        });
                    startAdded=good(browser->add_NavigationStarting(start,&startToken),"NAV_START");start->Release();
                    auto resource=new ResourceHandler(IID_ICoreWebView2WebResourceRequestedEventHandler,
                        [](ICoreWebView2*,ICoreWebView2WebResourceRequestedEventArgs* args)->HRESULT{
                            ICoreWebView2WebResourceRequest* request=nullptr;
                            if(SUCCEEDED(args->get_Request(&request))&&request){
                                LPWSTR raw=nullptr;
                                if(SUCCEEDED(request->get_Uri(&raw))&&raw){
                                    std::wstring uri(raw);CoTaskMemFree(raw);
                                    if(uri.rfind(L"about:",0)!=0&&uri.rfind(L"data:",0)!=0){
                                        ICoreWebView2WebResourceResponse* response=nullptr;
                                        if(SUCCEEDED(environment->CreateWebResourceResponse(nullptr,403,L"Blocked",L"",&response))&&response){args->put_Response(response);response->Release();}
                                    }
                                }request->Release();
                            }return S_OK;
                        });
                    good(browser->AddWebResourceRequestedFilter(L"*",COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL),"RESOURCE_FILTER");
                    resourceAdded=good(browser->add_WebResourceRequested(resource,&resourceToken),"RESOURCE_HANDLER");resource->Release();
                    auto nav=new NavHandler(IID_ICoreWebView2NavigationCompletedEventHandler,
                        [](ICoreWebView2* view,ICoreWebView2NavigationCompletedEventArgs* args)->HRESULT{
                            if(completed)return S_OK;
                            BOOL success=FALSE;args->get_IsSuccess(&success);
                            if(!success){finish(1,"NAVIGATION_FAILED");return S_OK;}
                            auto script=new ScriptHandler(IID_ICoreWebView2ExecuteScriptCompletedHandler,
                                [](HRESULT hr,LPCWSTR output)->HRESULT{
                                    if(!good(hr,"SCRIPT_RESULT")||!output){finish(1,"SCRIPT_FAILED");return S_OK;}
                                    std::wstring text(output);
                                    if(text.find(L"42")==std::wstring::npos||text.find(L"Orbit")==std::wstring::npos||text.find(L"null")==std::wstring::npos){
                                        finish(1,"HTML_OR_ORIGIN_ASSERTION_FAILED");return S_OK;
                                    }
                                    std::cout<<"INLINE_HTML_JS_AND_OPAQUE_ORIGIN_OK"<<std::endl;
                                    finish(0,"NATIVE_BROWSER_PROOF_PASSED");return S_OK;
                                });
                            good(view->ExecuteScript(L"JSON.stringify({answer:window.answer,text:document.getElementById('v').textContent,origin:location.origin})",script),"EXECUTE_SCRIPT");
                            script->Release();return S_OK;
                        });
                    navAdded=good(browser->add_NavigationCompleted(nav,&navToken),"NAV_COMPLETE");nav->Release();
                    if(startAdded&&resourceAdded&&navAdded)good(browser->NavigateToString(L"<!doctype html><p id='v'>Orbit</p><script>window.answer=42</script>"),"LOAD_HTML");
                    return S_OK;
                });
            good(env->CreateCoreWebView2Controller(host,ctrl),"CREATE_CONTROLLER");ctrl->Release();return S_OK;
        });
    good(create(nullptr,profile.c_str(),nullptr,envHandler),"CREATE_ENVIRONMENT");envHandler->Release();
    MSG msg{};while(!completed&&GetMessageW(&msg,nullptr,0,0)>0){TranslateMessage(&msg);DispatchMessageW(&msg);}
    KillTimer(host,1);
    if(browser){if(navAdded)browser->remove_NavigationCompleted(navToken);if(startAdded)browser->remove_NavigationStarting(startToken);if(resourceAdded)browser->remove_WebResourceRequested(resourceToken);browser->Release();}
    if(controller){controller->Close();controller->Release();}
    if(environment)environment->Release();
    DestroyWindow(host);FreeLibrary(loader);CoUninitialize();return result;
}

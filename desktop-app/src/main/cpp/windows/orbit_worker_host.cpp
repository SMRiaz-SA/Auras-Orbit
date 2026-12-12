// Windows worker lifecycle host. Inherits only the three RPC stream handles.
// No scheduling, CPU, memory, filesystem, or network limits.
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <iostream>
#include <string>
#include <vector>
#include <stdexcept>
#include <limits>

#ifndef PROC_THREAD_ATTRIBUTE_JOB_LIST
#define PROC_THREAD_ATTRIBUTE_JOB_LIST ProcThreadAttributeValue(13,FALSE,TRUE,FALSE)
#endif

struct Handle {
    HANDLE h=nullptr;
    Handle()=default;
    explicit Handle(HANDLE value):h(value){}
    Handle(const Handle&)=delete;
    Handle& operator=(const Handle&)=delete;
    ~Handle(){reset();}
    void reset(){if(h&&h!=INVALID_HANDLE_VALUE)CloseHandle(h);h=nullptr;}
};
static void check(bool ok,const char* message){
    if(!ok)throw std::runtime_error(std::string(message)+" win32="+std::to_string(GetLastError()));
}
static unsigned long long number(const wchar_t* value) {
    std::wstring s(value); size_t parsed=0;
    if(s.empty()||s.find_first_not_of(L"0123456789")!=std::wstring::npos)throw std::runtime_error("Invalid parent identity");
    auto n=std::stoull(s,&parsed);
    if(parsed!=s.size())throw std::runtime_error("Invalid parent identity");
    return n;
}
static unsigned long long epochMillis(FILETIME time) {
    ULARGE_INTEGER t{}; t.LowPart=time.dwLowDateTime;t.HighPart=time.dwHighDateTime;
    return t.QuadPart/10000ULL-11644473600000ULL;
}
// Quote each argument independently according to Windows CRT argument parsing.
static std::wstring quote(const std::wstring& value) {
    std::wstring out=L"\"";size_t slashes=0;
    for(wchar_t c:value) {
        if(c==L'\\') { ++slashes; continue; }
        if(c==L'"') { out.append(slashes*2+1,L'\\');out+=L'"'; }
        else { out.append(slashes,L'\\');out+=c; }
        slashes=0;
    }
    out.append(slashes*2,L'\\');out+=L'"';
    return out;
}
static std::wstring decodeArg(const wchar_t* raw) {
    std::wstring hex(raw);
    if(hex.empty()||hex[0]!=L'h'||(hex.size()-1)%2)throw std::runtime_error("Invalid encoded worker argument");
    auto digit=[](wchar_t c)->int{
        if(c>=L'0'&&c<=L'9')return c-L'0';
        if(c>=L'a'&&c<=L'f')return c-L'a'+10;
        return -1;
    };
    std::string bytes;
    for(size_t i=1;i<hex.size();i+=2){
        int a=digit(hex[i]),b=digit(hex[i+1]);
        if(a<0||b<0||(a==0&&b==0))throw std::runtime_error("Invalid encoded worker argument");
        bytes.push_back(static_cast<char>(a*16+b));
    }
    if(bytes.empty())return L"";
    int n=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,bytes.data(),static_cast<int>(bytes.size()),nullptr,0);
    if(n<=0)throw std::runtime_error("Invalid worker argument UTF-8");
    std::wstring result(n,L'\0');
    check(MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,bytes.data(),static_cast<int>(bytes.size()),result.data(),n)==n,"Decode worker argument");
    return result;
}
static void copyStd(DWORD id,Handle& out) {
    HANDLE source=GetStdHandle(id);
    check(source&&source!=INVALID_HANDLE_VALUE,"Missing RPC stream");
    check(DuplicateHandle(GetCurrentProcess(),source,GetCurrentProcess(),&out.h,0,TRUE,DUPLICATE_SAME_ACCESS)!=FALSE,
        "Duplicate RPC stream");
}
static void terminateOwnedJob(HANDLE job) {
    check(TerminateJobObject(job,125)!=FALSE,"Terminate remaining owned job processes");
    const auto deadline=GetTickCount64()+10000;
    while(true) {
        JOBOBJECT_BASIC_ACCOUNTING_INFORMATION accounting{};
        check(QueryInformationJobObject(job,JobObjectBasicAccountingInformation,&accounting,sizeof(accounting),nullptr)!=FALSE,
            "Read owned job accounting");
        if(accounting.ActiveProcesses==0)return;
        if(GetTickCount64()>=deadline)throw std::runtime_error("Owned job cleanup timed out");
        Sleep(20);
    }
}
int wmain(int argc,wchar_t** argv) {
    try {
        if(argc<5||std::wstring(argv[3])!=L"--hex")throw std::runtime_error("Expected parent PID, start time, --, executable and arguments");
        auto pid=number(argv[1]),expected=number(argv[2]);
        if(pid==0||pid>std::numeric_limits<DWORD>::max())throw std::runtime_error("Invalid parent PID");
        Handle parent(OpenProcess(SYNCHRONIZE|PROCESS_QUERY_LIMITED_INFORMATION,FALSE,static_cast<DWORD>(pid)));
        check(parent.h!=nullptr,"Open parent");
        FILETIME created{},exited{},kernel{},user{};
        check(GetProcessTimes(parent.h,&created,&exited,&kernel,&user)!=FALSE,"Parent creation time");
        if(epochMillis(created)!=expected||WaitForSingleObject(parent.h,0)!=WAIT_TIMEOUT)
            throw std::runtime_error("Parent identity changed or exited");
        Handle job(CreateJobObjectW(nullptr,nullptr));
        check(job.h!=nullptr,"Create worker job");
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
        limits.BasicLimitInformation.LimitFlags=JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        check(SetInformationJobObject(job.h,JobObjectExtendedLimitInformation,&limits,sizeof(limits))!=FALSE,"Set worker job lifecycle");
        Handle in,out,err;copyStd(STD_INPUT_HANDLE,in);copyStd(STD_OUTPUT_HANDLE,out);copyStd(STD_ERROR_HANDLE,err);
        SIZE_T bytes=0;InitializeProcThreadAttributeList(nullptr,2,0,&bytes);
        check(bytes>0,"Attribute size");
        std::vector<unsigned char> memory(bytes);
        auto attributes=reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(memory.data());
        check(InitializeProcThreadAttributeList(attributes,2,0,&bytes)!=FALSE,"Initialize attributes");
        struct AttributeGuard { LPPROC_THREAD_ATTRIBUTE_LIST value; ~AttributeGuard(){DeleteProcThreadAttributeList(value);} } guard{attributes};
        HANDLE jobs[]={job.h},streams[]={in.h,out.h,err.h};
        check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_JOB_LIST,jobs,sizeof(jobs),nullptr,nullptr)!=FALSE,"Assign job at creation");
        check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_HANDLE_LIST,streams,sizeof(streams),nullptr,nullptr)!=FALSE,"RPC handle list");
        STARTUPINFOEXW si{};si.StartupInfo.cb=sizeof(si);si.StartupInfo.dwFlags=STARTF_USESTDHANDLES;
        si.StartupInfo.hStdInput=in.h;si.StartupInfo.hStdOutput=out.h;si.StartupInfo.hStdError=err.h;
        si.lpAttributeList=attributes;
        std::wstring command;
        for(int i=4;i<argc;i++){if(i>4)command+=L' ';command+=quote(decodeArg(argv[i]));}
        std::wstring executable=decodeArg(argv[4]);
        PROCESS_INFORMATION pi{};
        check(CreateProcessW(executable.c_str(),command.data(),nullptr,nullptr,TRUE,
            EXTENDED_STARTUPINFO_PRESENT|CREATE_NO_WINDOW,nullptr,nullptr,&si.StartupInfo,&pi)!=FALSE,"Start worker in job");
        Handle worker(pi.hProcess),thread(pi.hThread);in.reset();out.reset();err.reset();
        HANDLE waits[]={parent.h,worker.h};
        DWORD status=WaitForMultipleObjects(2,waits,FALSE,INFINITE);
        if(status==WAIT_OBJECT_0){terminateOwnedJob(job.h);return 125;}
        check(status==WAIT_OBJECT_0+1,"Wait worker");
        DWORD code=1;check(GetExitCodeProcess(worker.h,&code)!=FALSE,"Worker exit code");
        terminateOwnedJob(job.h);
        return static_cast<int>(code);
    }catch(const std::exception& failure){std::cerr<<"Orbit worker host: "<<failure.what()<<std::endl;return 126;}
}

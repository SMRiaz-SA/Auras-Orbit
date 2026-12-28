// Controlled process-tree fixture. No plugin, app or unrelated process is touched.
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <iostream>
#include <string>
#include <vector>
#include <stdexcept>
#include <filesystem>
#include <fstream>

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
static void check(bool ok,const char* what){
    if(!ok)throw std::runtime_error(std::string(what)+" win32="+std::to_string(GetLastError()));
}
static std::wstring executable(){
    wchar_t path[32768];DWORD n=GetModuleFileNameW(nullptr,path,32768);
    check(n>0&&n<32768,"module path");return std::wstring(path,n);
}
static std::wstring command(const wchar_t* mode){return L"\""+executable()+L"\" "+mode;}
static std::filesystem::path pidFile(){return std::filesystem::path(executable()).parent_path()/L"grandchild.pid";}
static int child(){
    auto cmd=command(L"--grandchild");
    STARTUPINFOW si{};si.cb=sizeof(si);PROCESS_INFORMATION pi{};
    if(!CreateProcessW(nullptr,cmd.data(),nullptr,nullptr,FALSE,CREATE_NO_WINDOW,nullptr,nullptr,&si,&pi))return 3;
    Handle p(pi.hProcess),t(pi.hThread);
    {std::ofstream out(pidFile());out<<pi.dwProcessId<<std::endl;if(!out)return 4;}
    Sleep(INFINITE);return 0;
}
int main(int argc,char** argv){
    if(argc==2&&std::string(argv[1])=="--grandchild"){Sleep(INFINITE);return 0;}
    if(argc==2&&std::string(argv[1])=="--child")return child();
    if(argc!=1)return 2;
    try{
        Handle job(CreateJobObjectW(nullptr,nullptr));check(job.h!=nullptr,"CreateJobObject");
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
        limits.BasicLimitInformation.LimitFlags=JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        check(SetInformationJobObject(job.h,JobObjectExtendedLimitInformation,&limits,sizeof(limits))!=FALSE,"SetInformationJobObject");
        SIZE_T bytes=0;
        InitializeProcThreadAttributeList(nullptr,1,0,&bytes);
        check(bytes>0,"attribute sizing");
        std::vector<unsigned char> memory(bytes);
        auto attributes=reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(memory.data());
        check(InitializeProcThreadAttributeList(attributes,1,0,&bytes)!=FALSE,"initialize attributes");
        struct AttributeGuard {
            LPPROC_THREAD_ATTRIBUTE_LIST value;
            ~AttributeGuard(){DeleteProcThreadAttributeList(value);}
        } guard{attributes};
        HANDLE jobs[]={job.h};
        check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_JOB_LIST,jobs,sizeof(jobs),nullptr,nullptr)!=FALSE,"job list attribute");
        STARTUPINFOEXW si{};si.StartupInfo.cb=sizeof(si);si.lpAttributeList=attributes;
        PROCESS_INFORMATION pi{};auto cmd=command(L"--child");
        check(CreateProcessW(nullptr,cmd.data(),nullptr,nullptr,FALSE,
            EXTENDED_STARTUPINFO_PRESENT|CREATE_NO_WINDOW,nullptr,nullptr,&si.StartupInfo,&pi)!=FALSE,"atomic job launch");
        Handle process(pi.hProcess),thread(pi.hThread);
        BOOL inJob=FALSE;check(IsProcessInJob(process.h,job.h,&inJob)&&inJob,"worker in job");
        JOBOBJECT_BASIC_ACCOUNTING_INFORMATION accounting{};
        bool ready=false;DWORD grandchild=0;
        for(int i=0;i<100;i++){
            check(QueryInformationJobObject(job.h,JobObjectBasicAccountingInformation,&accounting,sizeof(accounting),nullptr)!=FALSE,"job accounting");
            {std::ifstream in(pidFile()); if(in>>grandchild && grandchild!=0 && accounting.ActiveProcesses>=2){ready=true;break;}}
            check(WaitForSingleObject(process.h,0)==WAIT_TIMEOUT,"worker alive");
            Sleep(50);
        }
        check(ready,"child and grandchild joined job");
        struct IdList {DWORD assigned;DWORD listed;ULONG_PTR ids[16];} ids{};
        check(QueryInformationJobObject(job.h,JobObjectBasicProcessIdList,&ids,sizeof(ids),nullptr)!=FALSE,"process list");
        check(ids.listed>=2,"expected worker and descendant");
        bool foundWorker=false,foundGrandchild=false;for(DWORD i=0;i<ids.listed;i++){foundWorker|=ids.ids[i]==pi.dwProcessId;foundGrandchild|=ids.ids[i]==grandchild;}
        check(foundWorker&&foundGrandchild,"exact fixture process identities in job");
        check(grandchild!=0,"grandchild identity");
        Handle grand(OpenProcess(SYNCHRONIZE|PROCESS_QUERY_LIMITED_INFORMATION,FALSE,grandchild));
        check(grand.h!=nullptr,"grandchild handle");
        check(IsProcessInJob(grand.h,job.h,&inJob)&&inJob,"grandchild in job");
        std::cout<<"JOB_ACTIVE_PROCESSES="<<accounting.ActiveProcesses<<" CPU_100NS="<<accounting.TotalUserTime.QuadPart+accounting.TotalKernelTime.QuadPart<<"\n";
        job.reset();
        check(WaitForSingleObject(process.h,10000)==WAIT_OBJECT_0,"worker terminated");
        check(WaitForSingleObject(grand.h,10000)==WAIT_OBJECT_0,"grandchild terminated");
        std::cout<<"WINDOWS_JOB_OBJECT_PROOF_PASSED\n";
        return 0;
    }catch(const std::exception& e){std::cerr<<e.what()<<"\n";return 1;}
}

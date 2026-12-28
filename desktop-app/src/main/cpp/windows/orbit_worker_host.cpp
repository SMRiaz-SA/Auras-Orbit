// Windows worker lifecycle host. Inherits only the three RPC stream handles.
// Compatibility mode enforces job lifetime only. Explicit AppContainer mode is for pre-staged, ACL-provisioned workers.
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <sddl.h>
#include <aclapi.h>
#include <memory>
#include <unordered_set>
#include <iostream>
#include <string>
#include <vector>
#include <stdexcept>
#include <limits>
#include <algorithm>
#include <cwchar>
#include <cstring>
#include <iterator>
#include <utility>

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
// The worker does not need arbitrary parent environment variables (including
// API credentials and JVM injection options). Keep OS/runtime prerequisites only.
static std::vector<wchar_t> workerEnvironment(const std::wstring& scopedDirectory = L"") {
    const wchar_t* allowed[] = {
        L"SystemRoot", L"WINDIR", L"SystemDrive", L"ComSpec", L"PATH", L"PATHEXT",
        L"TEMP", L"TMP", L"USERPROFILE", L"HOMEDRIVE", L"HOMEPATH", L"APPDATA",
        L"LOCALAPPDATA", L"ProgramData", L"ProgramFiles", L"ProgramFiles(x86)",
        L"CommonProgramFiles", L"CommonProgramFiles(x86)", L"PROCESSOR_ARCHITECTURE",
        L"NUMBER_OF_PROCESSORS", L"OS", L"USERNAME", L"USERDOMAIN", L"LANG", L"LC_ALL"
    };
    LPWCH raw = GetEnvironmentStringsW();
    check(raw != nullptr, "Read worker environment");
    struct EnvGuard { LPWCH value; ~EnvGuard(){FreeEnvironmentStringsW(value);} } guard{raw};
    std::vector<std::wstring> entries;
    for (const wchar_t* entry = raw; *entry; entry += std::wcslen(entry) + 1) {
        std::wstring value(entry);
        auto separator = value.find(L'=');
        if (separator == std::wstring::npos || separator == 0) continue;
        auto name = value.substr(0, separator);
        if (!scopedDirectory.empty() && !std::any_of(std::begin(allowed), std::begin(allowed)+3, [&](const wchar_t* candidate) {
            return CompareStringOrdinal(name.c_str(), -1, candidate, -1, TRUE) == CSTR_EQUAL;
        })) continue;
        if (std::any_of(std::begin(allowed), std::end(allowed), [&](const wchar_t* candidate) {
            return CompareStringOrdinal(name.c_str(), -1, candidate, -1, TRUE) == CSTR_EQUAL;
        })) entries.push_back(std::move(value));
    }
    if (!scopedDirectory.empty()) {
        for (const wchar_t* key : {L"TEMP", L"TMP", L"USERPROFILE", L"APPDATA", L"LOCALAPPDATA"})
            entries.push_back(std::wstring(key) + L"=" + scopedDirectory);
    }
    std::sort(entries.begin(), entries.end(), [](const auto& a, const auto& b) {
        return CompareStringOrdinal(a.c_str(), -1, b.c_str(), -1, TRUE) == CSTR_LESS_THAN;
    });
    std::vector<wchar_t> block;
    for (const auto& entry : entries) {
        block.insert(block.end(), entry.begin(), entry.end());
        block.push_back(L'\0');
    }
    if (block.empty()) block.push_back(L'\0');
    block.push_back(L'\0');
    return block;
}

// The caller must provision a unique package SID and ACL-scoped runtime/storage first.
struct PackageSid {
    PSID value=nullptr;
    ~PackageSid(){if(value) LocalFree(value);}
    void parse(const std::wstring& encoded) {
        check(ConvertStringSidToSidW(encoded.c_str(),&value)!=FALSE,"Parse package SID");
        SID_IDENTIFIER_AUTHORITY authority=SECURITY_APP_PACKAGE_AUTHORITY;
        if(!IsValidSid(value) || *GetSidSubAuthorityCount(value)!=8 ||
           std::memcmp(GetSidIdentifierAuthority(value),&authority,sizeof(authority))!=0 ||
           *GetSidSubAuthority(value,0)!=2)
            throw std::runtime_error("Expected dedicated AppContainer SID");
    }
};
static void verifyScopedDirectory(const std::wstring& path, PSID packageSid) {
    Handle directory(CreateFileW(path.c_str(), FILE_LIST_DIRECTORY | READ_CONTROL, FILE_SHARE_READ,
        nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
    check(directory.h != INVALID_HANDLE_VALUE && directory.h != nullptr, "Open scoped directory");
    BY_HANDLE_FILE_INFORMATION info{};
    check(GetFileInformationByHandle(directory.h, &info) != FALSE &&
        (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) &&
        !(info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT), "Verify scoped directory");
    PSID owner = nullptr;
    PACL dacl = nullptr;
    PSECURITY_DESCRIPTOR descriptor = nullptr;
    DWORD result = GetSecurityInfo(directory.h, SE_FILE_OBJECT,
        OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION, &owner, nullptr, &dacl, nullptr, &descriptor);
    check(result == ERROR_SUCCESS && descriptor != nullptr, "Read scoped directory ACL");
    struct DescriptorGuard { PSECURITY_DESCRIPTOR value; ~DescriptorGuard(){ LocalFree(value); } } guard{descriptor};
    SECURITY_DESCRIPTOR_CONTROL control{};
    DWORD revision = 0;
    check(GetSecurityDescriptorControl(descriptor, &control, &revision) != FALSE &&
        (control & SE_DACL_PROTECTED) && dacl && IsValidAcl(dacl), "Require protected scoped ACL");
    Handle token;
    check(OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token.h) != FALSE, "Read supervisor token");
    DWORD size = 0;
    GetTokenInformation(token.h, TokenUser, nullptr, 0, &size);
    check(size > 0 && size <= 65536, "Supervisor token size");
    std::vector<unsigned char> userBytes(size);
    check(GetTokenInformation(token.h, TokenUser, userBytes.data(), size, &size) != FALSE, "Read supervisor identity");
    PSID user = reinterpret_cast<TOKEN_USER*>(userBytes.data())->User.Sid;
    auto trusted = [&](PSID sid) {
        return sid && IsValidSid(sid) && (EqualSid(sid, user) ||
            IsWellKnownSid(sid, WinLocalSystemSid) || IsWellKnownSid(sid, WinBuiltinAdministratorsSid));
    };
    check(trusted(owner), "Require trusted scoped directory owner");
    for (DWORD index = 0; index < dacl->AceCount; ++index) {
        void* raw = nullptr;
        check(GetAce(dacl, index, &raw) != FALSE && raw, "Read scoped ACE");
        auto header = static_cast<ACE_HEADER*>(raw);
        if (header->AceType == ACCESS_DENIED_ACE_TYPE) continue;
        check(header->AceType == ACCESS_ALLOWED_ACE_TYPE, "Reject unsupported scoped ACE");
        auto ace = static_cast<ACCESS_ALLOWED_ACE*>(raw);
        PSID sid = &ace->SidStart;
        check(sid && IsValidSid(sid) && (trusted(sid) || EqualSid(sid, packageSid)),
            "Reject broad scoped directory access");
        if (!trusted(sid) && !(header->AceFlags & INHERIT_ONLY_ACE)) {
            // The package may create children, but cannot alter the scoped root,
            // its ACL, owner, attributes or reparse state. Descendant permissions
            // may be supplied separately by inherit-only ACEs.
            constexpr DWORD permitted = FILE_GENERIC_READ | FILE_GENERIC_EXECUTE |
                FILE_ADD_FILE | FILE_ADD_SUBDIRECTORY;
            check((ace->Mask & ~permitted) == 0, "Reject mutable scoped root");
        }
    }
}
struct PinnedPaths {
    std::vector<std::unique_ptr<Handle>> handles;
    std::unordered_set<std::wstring> paths;
    void push_back(std::unique_ptr<Handle> handle) {
        check(handles.size() < 16384, "Pinned path budget exceeded");
        handles.push_back(std::move(handle));
    }
};
static bool isTrustedInstaller(PSID sid) {
    struct InstallerIdentity {
        PSID value = nullptr;
        InstallerIdentity() {
            ConvertStringSidToSidW(L"S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464", &value);
        }
        ~InstallerIdentity() { if (value) LocalFree(value); }
    };
    static const InstallerIdentity installer;
    return sid && installer.value && IsValidSid(sid) && EqualSid(sid, installer.value);
}
static void verifyImmutablePath(const std::wstring& path, PSID packageSid, PinnedPaths& pins,
        bool requireInstallerOwner = false) {
    // Strict mode only. Reject redirected components and writable ACLs for
    // principals other than the trusted supervisor and Windows administrators.
    check(path.size() >= 4 && path[1] == L':' && path[2] == L'\\', "Require absolute local path");
    Handle token;
    check(OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token.h) != FALSE, "Read supervisor token");
    DWORD size = 0;
    GetTokenInformation(token.h, TokenUser, nullptr, 0, &size);
    check(size > 0 && size <= 65536, "Supervisor token size");
    std::vector<unsigned char> userBytes(size);
    check(GetTokenInformation(token.h, TokenUser, userBytes.data(), size, &size) != FALSE, "Read supervisor identity");
    PSID user = reinterpret_cast<TOKEN_USER*>(userBytes.data())->User.Sid;
    auto trusted = [&](PSID sid) {
        return sid && IsValidSid(sid) && !EqualSid(sid, packageSid) && (EqualSid(sid, user) ||
            IsWellKnownSid(sid, WinLocalSystemSid) || IsWellKnownSid(sid, WinBuiltinAdministratorsSid) ||
            isTrustedInstaller(sid));
    };
    check(path.find(L"\\..") == std::wstring::npos && path.find(L"\\.\\") == std::wstring::npos &&
        path.find(L':', 2) == std::wstring::npos, "Reject noncanonical immutable path");
    std::vector<std::wstring> components;
    std::wstring component = path;
    while (component.size() >= 3) {
        components.push_back(component);
        if (component.size() == 3) break;
        auto separator = component.find_last_of(L'\\');
        check(separator != std::wstring::npos && separator >= 2, "Invalid immutable path");
        component.resize(separator == 2 ? 3 : separator);
    }
    std::reverse(components.begin(), components.end());
    for (const auto& component : components) {
        if (pins.paths.count(component) && !(requireInstallerOwner && component == path)) continue;
        auto file = std::make_unique<Handle>(CreateFileW(component.c_str(), GENERIC_READ | READ_CONTROL, FILE_SHARE_READ,
            nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
        check(file->h && file->h != INVALID_HANDLE_VALUE, "Open immutable path component");
        BY_HANDLE_FILE_INFORMATION info{};
        check(GetFileInformationByHandle(file->h, &info) != FALSE &&
            !(info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT), "Reject redirected immutable path");
        check((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) || info.nNumberOfLinks == 1,
            "Reject hard-linked immutable file");
        PSID owner = nullptr;
        PACL dacl = nullptr;
        PSECURITY_DESCRIPTOR descriptor = nullptr;
        DWORD result = GetSecurityInfo(file->h, SE_FILE_OBJECT,
            OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION, &owner, nullptr, &dacl, nullptr, &descriptor);
        check(result == ERROR_SUCCESS && descriptor, "Read immutable path ACL");
        struct DescriptorGuard { PSECURITY_DESCRIPTOR value; ~DescriptorGuard(){ LocalFree(value); } } guard{descriptor};
        check(trusted(owner) && dacl && IsValidAcl(dacl), "Require trusted immutable path owner and ACL");
        if (requireInstallerOwner && component == path) {
            check(IsWellKnownSid(owner, WinLocalSystemSid) ||
                IsWellKnownSid(owner, WinBuiltinAdministratorsSid) || isTrustedInstaller(owner),
                "Require installer-owned SID record");
        }
        constexpr DWORD writes = GENERIC_ALL | GENERIC_WRITE | DELETE | WRITE_DAC | WRITE_OWNER |
            FILE_WRITE_DATA | FILE_APPEND_DATA | FILE_WRITE_EA | FILE_WRITE_ATTRIBUTES | FILE_DELETE_CHILD;
        for (DWORD i = 0; i < dacl->AceCount; ++i) {
            void* raw = nullptr;
            check(GetAce(dacl, i, &raw) != FALSE && raw, "Read immutable path ACE");
            auto header = static_cast<ACE_HEADER*>(raw);
            if ((header->AceFlags & INHERIT_ONLY_ACE) || header->AceType == ACCESS_DENIED_ACE_TYPE) continue;
            check(header->AceType == ACCESS_ALLOWED_ACE_TYPE, "Reject unsupported immutable path ACE");
            auto ace = static_cast<ACCESS_ALLOWED_ACE*>(raw);
            // Volume roots normally allow creating directories. Existing path
            // components are pinned separately and cannot be replaced.
            const DWORD prohibited = component.size() == 3 ? (writes & ~FILE_ADD_SUBDIRECTORY) : writes;
            if (requireInstallerOwner && component == path && (ace->Mask & prohibited)) {
                PSID principal = &ace->SidStart;
                check(IsWellKnownSid(principal, WinLocalSystemSid) ||
                    IsWellKnownSid(principal, WinBuiltinAdministratorsSid) || isTrustedInstaller(principal),
                    "Reject writable installer-owned path");
            }
            check(!(ace->Mask & prohibited) || trusted(&ace->SidStart), "Reject writable immutable path");
        }
        pins.push_back(std::move(file));
        pins.paths.insert(component);

    }
}
static void verifyRuntimeTree(const std::wstring& directory, PSID sid, PinnedPaths& pins,
        unsigned& count, unsigned depth) {
    check(depth <= 12 && count < 8192, "Runtime tree exceeds verification budget");
    WIN32_FIND_DATAW entry{};
    HANDLE search = FindFirstFileW((directory + L"\\*").c_str(), &entry);
    check(search != INVALID_HANDLE_VALUE, "Enumerate runtime directory");
    struct FindGuard { HANDLE value; ~FindGuard(){ FindClose(value); } } guard{search};
    do {
        std::wstring name(entry.cFileName);
        if (name == L"." || name == L"..") continue;
        check(++count <= 8192, "Runtime tree exceeds verification budget");
        check(!(entry.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT), "Reject redirected runtime entry");
        auto path = directory + L"\\" + name;
        verifyImmutablePath(path, sid, pins);
        if (entry.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) verifyRuntimeTree(path, sid, pins, count, depth + 1);
    } while (FindNextFileW(search, &entry));
    check(GetLastError() == ERROR_NO_MORE_FILES, "Complete runtime enumeration");
}
static std::vector<unsigned char> tokenInfo(HANDLE token,TOKEN_INFORMATION_CLASS kind) {
    DWORD size=0;
    GetTokenInformation(token,kind,nullptr,0,&size);
    if(size==0 || size>1024*1024)throw std::runtime_error("Invalid token information size");
    std::vector<unsigned char> data(size);
    check(GetTokenInformation(token,kind,data.data(),size,&size)!=FALSE,"Read child token");
    return data;
}
static void verifyContainer(HANDLE child,HANDLE job,PSID expected) {
    Handle token;
    check(OpenProcessToken(child,TOKEN_QUERY,&token.h)!=FALSE,"Open child token");
    DWORD container=0,size=0;
    check(GetTokenInformation(token.h,TokenIsAppContainer,&container,sizeof(container),&size)!=FALSE && container!=0,"Require AppContainer");
    auto identity=tokenInfo(token.h,TokenAppContainerSid);
    auto info=reinterpret_cast<TOKEN_APPCONTAINER_INFORMATION*>(identity.data());
    check(info->TokenAppContainer!=nullptr && EqualSid(info->TokenAppContainer,expected)!=FALSE,"Verify AppContainer identity");
    auto capabilities=tokenInfo(token.h,TokenCapabilities);
    check(reinterpret_cast<TOKEN_GROUPS*>(capabilities.data())->GroupCount==0,"Require no capability grants");
    BOOL assigned=FALSE;
    check(IsProcessInJob(child,job,&assigned)!=FALSE && assigned,"Verify job membership");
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
        if(argc<5)throw std::runtime_error("Missing worker arguments");
        const std::wstring mode(argv[3]);
        const bool isolated=mode==L"--appcontainer-hex";
        if((!isolated && mode!=L"--hex") || (isolated && argc<7))
            throw std::runtime_error("Unknown or incomplete worker launch mode");
        PackageSid sid;
        std::wstring scopedDirectory;
        PinnedPaths pinnedPaths;
        const int first=isolated?6:4;
        if(isolated) {
            sid.parse(decodeArg(argv[4]));
            scopedDirectory=decodeArg(argv[5]);
            const DWORD flags=GetFileAttributesW(scopedDirectory.c_str());
            if(flags==INVALID_FILE_ATTRIBUTES || !(flags&FILE_ATTRIBUTE_DIRECTORY) || (flags&FILE_ATTRIBUTE_REPARSE_POINT))
                throw std::runtime_error("Expected pre-staged non-reparse working directory");

            // Strict mode supports the packaged worker protocol only.
            check(argc >= 10 && decodeArg(argv[7]) == L"--auras-plugin-worker", "Require packaged strict worker");
            auto executable = decodeArg(argv[6]);
            verifyImmutablePath(executable, sid.value, pinnedPaths);
            verifyImmutablePath(decodeArg(argv[8]), sid.value, pinnedPaths);
            auto parentSeparator = scopedDirectory.find_last_of(L'\\');
            check(parentSeparator > 2 && parentSeparator != std::wstring::npos, "Require scoped parent");
            const auto scopeParent = scopedDirectory.substr(0, parentSeparator);
            verifyImmutablePath(scopeParent, sid.value, pinnedPaths, true);
            // Bind the requested identity to the protected record in this scope.
            const auto recordPath = scopeParent + L"\\sid.txt";
            verifyImmutablePath(recordPath, sid.value, pinnedPaths, true);
            Handle record(CreateFileW(recordPath.c_str(), GENERIC_READ, FILE_SHARE_READ,
                nullptr, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
            check(record.h && record.h != INVALID_HANDLE_VALUE, "Open protected SID record");
            char recordBytes[257]{};
            DWORD read = 0;
            check(ReadFile(record.h, recordBytes, 256, &read, nullptr) != FALSE && read > 0 &&
                read < 256, "Read bounded SID record");
            std::string recordText(recordBytes, read);
            while (!recordText.empty() && (recordText.back() == '\r' || recordText.back() == '\n'))
                recordText.pop_back();
            check(recordText.size() <= 184 && recordText.find_first_not_of("S-0123456789") == std::string::npos,
                "Validate SID record encoding");
            std::wstring recordSid(recordText.begin(), recordText.end());
            PackageSid recorded;
            recorded.parse(recordSid);
            check(EqualSid(recorded.value, sid.value) != FALSE, "Match protected scoped SID");
            auto scopePin = std::make_unique<Handle>(CreateFileW(scopedDirectory.c_str(), FILE_LIST_DIRECTORY | READ_CONTROL,
                FILE_SHARE_READ, nullptr, OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
            check(scopePin->h && scopePin->h != INVALID_HANDLE_VALUE, "Pin scoped directory");
BY_HANDLE_FILE_INFORMATION scopeInfo{};
            check(GetFileInformationByHandle(scopePin->h, &scopeInfo) != FALSE &&
                (scopeInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) &&
                !(scopeInfo.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT), "Reject redirected scoped directory");
            verifyScopedDirectory(scopedDirectory, sid.value);
            pinnedPaths.push_back(std::move(scopePin));
            auto runtimeSeparator = executable.find_last_of(L'\\');
            check(runtimeSeparator > 2 && runtimeSeparator != std::wstring::npos, "Require runtime directory");
            unsigned runtimeCount = 0;
            verifyRuntimeTree(executable.substr(0, runtimeSeparator), sid.value, pinnedPaths, runtimeCount, 0);
        }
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
        limits.BasicLimitInformation.LimitFlags=JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
        // Includes JVM, helper processes and browser descendants; no breakaway is enabled.
        limits.BasicLimitInformation.ActiveProcessLimit=64;
        check(SetInformationJobObject(job.h,JobObjectExtendedLimitInformation,&limits,sizeof(limits))!=FALSE,"Set worker job lifecycle");
        Handle in,out,err;copyStd(STD_INPUT_HANDLE,in);copyStd(STD_OUTPUT_HANDLE,out);copyStd(STD_ERROR_HANDLE,err);
        const DWORD count=isolated?4:2;
        SIZE_T bytes=0;InitializeProcThreadAttributeList(nullptr,count,0,&bytes);
        check(bytes>0,"Attribute size");
        std::vector<unsigned char> memory(bytes);
        auto attributes=reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(memory.data());
        check(InitializeProcThreadAttributeList(attributes,count,0,&bytes)!=FALSE,"Initialize attributes");
        struct AttributeGuard { LPPROC_THREAD_ATTRIBUTE_LIST value; ~AttributeGuard(){DeleteProcThreadAttributeList(value);} } guard{attributes};
        HANDLE jobs[]={job.h},streams[]={in.h,out.h,err.h};
        check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_JOB_LIST,jobs,sizeof(jobs),nullptr,nullptr)!=FALSE,"Assign job at creation");
        check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_HANDLE_LIST,streams,sizeof(streams),nullptr,nullptr)!=FALSE,"RPC handle list");
        SECURITY_CAPABILITIES security{};
        DWORD packagesPolicy=PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT;
        if(isolated) {
            security.AppContainerSid=sid.value;
            check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES,&security,sizeof(security),nullptr,nullptr)!=FALSE,"Set AppContainer at creation");
            check(UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY,&packagesPolicy,sizeof(packagesPolicy),nullptr,nullptr)!=FALSE,"Opt out of all-application-packages access");
        }
        STARTUPINFOEXW si{};si.StartupInfo.cb=sizeof(si);si.StartupInfo.dwFlags=STARTF_USESTDHANDLES;
        si.StartupInfo.hStdInput=in.h;si.StartupInfo.hStdOutput=out.h;si.StartupInfo.hStdError=err.h;
        si.lpAttributeList=attributes;
        std::wstring command;
        for(int i=first;i<argc;i++){if(i>first)command+=L' ';command+=quote(decodeArg(argv[i]));}
        std::wstring executable=decodeArg(argv[first]);
        PROCESS_INFORMATION pi{};
        auto environment = workerEnvironment(scopedDirectory);
        check(CreateProcessW(executable.c_str(),command.data(),nullptr,nullptr,TRUE,
            EXTENDED_STARTUPINFO_PRESENT|CREATE_NO_WINDOW|CREATE_UNICODE_ENVIRONMENT|(isolated?CREATE_SUSPENDED:0),environment.data(),isolated?scopedDirectory.c_str():nullptr,&si.StartupInfo,&pi)!=FALSE,"Start worker in job");
        Handle worker(pi.hProcess),thread(pi.hThread);in.reset();out.reset();err.reset();
        if(isolated) {
            verifyContainer(worker.h,job.h,sid.value);
            check(WaitForSingleObject(parent.h,0)==WAIT_TIMEOUT,"Parent still alive");
            check(ResumeThread(thread.h)==1,"Resume verified child");
        }
        HANDLE waits[]={parent.h,worker.h};
        DWORD status=WaitForMultipleObjects(2,waits,FALSE,INFINITE);
        if(status==WAIT_OBJECT_0){terminateOwnedJob(job.h);return 125;}
        check(status==WAIT_OBJECT_0+1,"Wait worker");
        DWORD code=1;check(GetExitCodeProcess(worker.h,&code)!=FALSE,"Worker exit code");
        terminateOwnedJob(job.h);
        return static_cast<int>(code);
    }catch(const std::exception& failure){std::cerr<<"Orbit worker host: "<<failure.what()<<std::endl;return 126;}
}

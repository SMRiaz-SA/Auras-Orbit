#pragma once

#include <windows.h>
#include <string>

// Resolve only relative to the loaded bridge, never the process working directory.
inline std::wstring bridgeDirectory() {
    static int moduleMarker;
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                            GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            reinterpret_cast<LPCWSTR>(&moduleMarker), &module)) return {};
    wchar_t path[32768];
    const DWORD length = GetModuleFileNameW(module, path, 32768);
    if (!length || length >= 32768) return {};
    std::wstring result(path, length);
    const auto slash = result.find_last_of(L"\\/");
    if (slash == std::wstring::npos) return {};
    return result.substr(0, slash);
}

inline HMODULE loadBundledWebViewLoader() {
    static HMODULE module = []() -> HMODULE {
        const auto directory = bridgeDirectory();
        if (directory.empty()) return nullptr;
        return LoadLibraryExW((directory + L"\\WebView2Loader.dll").c_str(), nullptr,
                              LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    }();
    return module;
}

inline HMODULE loadBundledMpv() {
    const auto directory = bridgeDirectory();
    const auto slash = directory.find_last_of(L"\\/");
    if (slash == std::wstring::npos) return nullptr;
    const auto path = directory.substr(0, slash) + L"\\mpv\\libmpv-2.dll";
    return LoadLibraryExW(path.c_str(), nullptr,
                          LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
}

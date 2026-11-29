// hdr_dxgi_bridge.cpp
// Native Windows HDR10 (Rec.2020 + ST.2084 PQ) DXGI + DirectComposition + WGL_NV_DX_interop2 bridge
// for Minecraft 26.3 TrueHDR Fabric Mod.

#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d3d11_4.h>
#include <dxgi1_6.h>
#include <dcomp.h>
#include <GL/gl.h>
#include <jni.h>

#include <cstdio>
#include <cstdint>
#include <cstring>
#include <string>
#include <sstream>
#include <algorithm>

#pragma comment(lib, "d3d11.lib")
#pragma comment(lib, "dxgi.lib")
#pragma comment(lib, "dcomp.lib")
#pragma comment(lib, "opengl32.lib")
#pragma comment(lib, "user32.lib")
#pragma comment(lib, "gdi32.lib")

// WGL_NV_DX_interop / WGL_NV_DX_interop2 definitions
#define WGL_ACCESS_READ_ONLY_NV     0x0000
#define WGL_ACCESS_READ_WRITE_NV    0x0001
#define WGL_ACCESS_WRITE_DISCARD_NV 0x0002

typedef HANDLE (WINAPI *PFNWGLDXOPENDEVICENVPROC)(void* dxDevice);
typedef BOOL   (WINAPI *PFNWGLDXCLOSEDEVICENVPROC)(HANDLE hDevice);
typedef HANDLE (WINAPI *PFNWGLDXREGISTEROBJECTNVPROC)(HANDLE hDevice, void* dxObject, GLuint name, GLenum type, GLenum access);
typedef BOOL   (WINAPI *PFNWGLDXUNREGISTEROBJECTNVPROC)(HANDLE hDevice, HANDLE hObject);
typedef BOOL   (WINAPI *PFNWGLDXLOCKOBJECTSNVPROC)(HANDLE hDevice, GLint count, HANDLE* hObjects);
typedef BOOL   (WINAPI *PFNWGLDXUNLOCKOBJECTSNVPROC)(HANDLE hDevice, GLint count, HANDLE* hObjects);

template<typename T>
static void SafeRelease(T*& ptr) {
    if (ptr) {
        ptr->Release();
        ptr = nullptr;
    }
}

struct HdrContext {
    HWND hwnd = nullptr;
    HMONITOR currentMonitor = nullptr;
    int width = 0;
    int height = 0;

    IDXGIFactory4* dxgiFactory = nullptr;
    IDXGIAdapter1* adapter = nullptr;
    ID3D11Device* d3dDevice = nullptr;
    ID3D11DeviceContext* d3dContext = nullptr;

    IDCompositionDevice* dcompDevice = nullptr;
    IDCompositionTarget* dcompTarget = nullptr;
    IDCompositionVisual* dcompVisual = nullptr;

    IDXGISwapChain1* swapChain1 = nullptr;
    IDXGISwapChain3* swapChain3 = nullptr;
    IDXGISwapChain4* swapChain4 = nullptr;

    ID3D11Texture2D* interopTex = nullptr;

    // WGL_NV_DX_interop2
    PFNWGLDXOPENDEVICENVPROC       wglDXOpenDeviceNV = nullptr;
    PFNWGLDXCLOSEDEVICENVPROC      wglDXCloseDeviceNV = nullptr;
    PFNWGLDXREGISTEROBJECTNVPROC   wglDXRegisterObjectNV = nullptr;
    PFNWGLDXUNREGISTEROBJECTNVPROC wglDXUnregisterObjectNV = nullptr;
    PFNWGLDXLOCKOBJECTSNVPROC      wglDXLockObjectsNV = nullptr;
    PFNWGLDXUNLOCKOBJECTSNVPROC    wglDXUnlockObjectsNV = nullptr;

    HANDLE wglDxDevice = nullptr;
    HANDLE wglDxObject = nullptr;
    GLuint glInteropTex = 0;
    bool locked = false;

    // Diagnostics & runtime health
    std::string adapterName;
    std::string outputName;
    UINT outputBitsPerColor = 0;
    int outputColorSpace = -1;
    float outputMinLum = 0.0f;
    float outputMaxLum = 1000.0f;
    float outputMaxFFLum = 1000.0f;
    bool hdrColorSpaceSet = false;
    bool hdrMetadataSet = false;
    bool visualAttached = false;
    bool deviceLost = false;
    std::string lastError;
};

static void SetVisualAttached(HdrContext* ctx, bool attached) {
    if (!ctx || !ctx->dcompVisual || !ctx->dcompDevice) return;
    if (ctx->visualAttached == attached) return;
    ctx->dcompVisual->SetContent(attached ? (IUnknown*)ctx->swapChain1 : nullptr);
    ctx->dcompDevice->Commit();
    ctx->visualAttached = attached;
}

static bool LoadWglInterop(HdrContext* ctx) {
    ctx->wglDXOpenDeviceNV       = (PFNWGLDXOPENDEVICENVPROC)wglGetProcAddress("wglDXOpenDeviceNV");
    ctx->wglDXCloseDeviceNV      = (PFNWGLDXCLOSEDEVICENVPROC)wglGetProcAddress("wglDXCloseDeviceNV");
    ctx->wglDXRegisterObjectNV   = (PFNWGLDXREGISTEROBJECTNVPROC)wglGetProcAddress("wglDXRegisterObjectNV");
    ctx->wglDXUnregisterObjectNV = (PFNWGLDXUNREGISTEROBJECTNVPROC)wglGetProcAddress("wglDXUnregisterObjectNV");
    ctx->wglDXLockObjectsNV      = (PFNWGLDXLOCKOBJECTSNVPROC)wglGetProcAddress("wglDXLockObjectsNV");
    ctx->wglDXUnlockObjectsNV    = (PFNWGLDXUNLOCKOBJECTSNVPROC)wglGetProcAddress("wglDXUnlockObjectsNV");

    if (!ctx->wglDXOpenDeviceNV || !ctx->wglDXCloseDeviceNV ||
        !ctx->wglDXRegisterObjectNV || !ctx->wglDXUnregisterObjectNV ||
        !ctx->wglDXLockObjectsNV || !ctx->wglDXUnlockObjectsNV) {
        ctx->lastError = "WGL_NV_DX_interop2 functions unavailable in current OpenGL context";
        return false;
    }
    return true;
}

static std::string WideToUtf8(const wchar_t* wstr) {
    if (!wstr) return "";
    int needed = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return "";
    std::string out(needed - 1, '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, out.data(), needed, nullptr, nullptr);
    return out;
}

static bool SelectAdapterForWindow(HdrContext* ctx, HWND hwnd) {
    HMONITOR hMon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    ctx->currentMonitor = hMon;

    IDXGIAdapter1* bestAdapter = nullptr;
    IDXGIOutput* bestOutput = nullptr;

    for (UINT i = 0;; ++i) {
        IDXGIAdapter1* adp = nullptr;
        HRESULT hr = ctx->dxgiFactory->EnumAdapters1(i, &adp);
        if (FAILED(hr) || !adp) break;

        DXGI_ADAPTER_DESC1 adpDesc{};
        adp->GetDesc1(&adpDesc);
        if (adpDesc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) {
            adp->Release();
            continue;
        }
        for (UINT j = 0;; ++j) {
            IDXGIOutput* out = nullptr;
            HRESULT ohr = adp->EnumOutputs(j, &out);
            if (FAILED(ohr) || !out) break;
            DXGI_OUTPUT_DESC odesc{};
            if (SUCCEEDED(out->GetDesc(&odesc)) && odesc.Monitor == hMon) {
                bestAdapter = adp;
                bestOutput = out;
                break;
            }
            out->Release();
        }
        if (bestAdapter) break;
        adp->Release();
    }

    if (!bestAdapter) {
        for (UINT i = 0;; ++i) {
            IDXGIAdapter1* adp = nullptr;
            HRESULT hr = ctx->dxgiFactory->EnumAdapters1(i, &adp);
            if (FAILED(hr) || !adp) break;
            DXGI_ADAPTER_DESC1 adpDesc{};
            adp->GetDesc1(&adpDesc);
            if (!(adpDesc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE)) {
                bestAdapter = adp;
                adp->EnumOutputs(0, &bestOutput);
                break;
            }
            adp->Release();
        }
    }

    if (!bestAdapter) {
        ctx->lastError = "No hardware DXGI adapter found";
        return false;
    }

    ctx->adapter = bestAdapter;
    DXGI_ADAPTER_DESC1 adpDesc{};
    ctx->adapter->GetDesc1(&adpDesc);
    ctx->adapterName = WideToUtf8(adpDesc.Description);

    if (bestOutput) {
        IDXGIOutput6* out6 = nullptr;
        if (SUCCEEDED(bestOutput->QueryInterface(IID_PPV_ARGS(&out6))) && out6) {
            DXGI_OUTPUT_DESC1 desc1{};
            if (SUCCEEDED(out6->GetDesc1(&desc1))) {
                ctx->outputName = WideToUtf8(desc1.DeviceName);
                ctx->outputBitsPerColor = desc1.BitsPerColor;
                ctx->outputColorSpace = (int)desc1.ColorSpace;
                ctx->outputMinLum = desc1.MinLuminance;
                ctx->outputMaxLum = desc1.MaxLuminance;
                ctx->outputMaxFFLum = desc1.MaxFullFrameLuminance;
            }
            out6->Release();
        }
        bestOutput->Release();
    }

    // Require active Windows HDR (DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020 == 12) so we never push raw PQ to an SDR desktop!
    if (ctx->outputColorSpace != (int)DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020) {
        char buf[160];
        snprintf(buf, sizeof(buf), "Target monitor '%s' is not in Windows HDR mode (DXGI_CS=%d, expected 12)",
                 ctx->outputName.c_str(), ctx->outputColorSpace);
        ctx->lastError = buf;
        return false;
    }

    return true;
}

static bool ApplyHdr10Metadata(HdrContext* ctx, float maxCllNits, float maxFallNits, float maxMasteringNits) {
    if (!ctx || !ctx->swapChain4) return false;
    DXGI_HDR_METADATA_HDR10 meta{};
    // ITU-R BT.2020 chromaticity primaries in 0.00002 units (x * 50000)
    meta.RedPrimary[0]   = 35400; // 0.708
    meta.RedPrimary[1]   = 14600; // 0.292
    meta.GreenPrimary[0] = 8500;  // 0.170
    meta.GreenPrimary[1] = 39850; // 0.797
    meta.BluePrimary[0]  = 6550;  // 0.131
    meta.BluePrimary[1]  = 2300;  // 0.046
    // D65 white point (0.3127, 0.3290)
    meta.WhitePoint[0]   = 15635;
    meta.WhitePoint[1]   = 16450;

    // MaxMasteringLuminance: whole nits; MinMasteringLuminance: 0.0001 nit units
    meta.MaxMasteringLuminance = (UINT)std::clamp(maxMasteringNits, 100.0f, 10000.0f);
    meta.MinMasteringLuminance = 50; // 0.005 nits
    meta.MaxContentLightLevel  = (UINT16)std::clamp(maxCllNits, 100.0f, 10000.0f);
    meta.MaxFrameAverageLightLevel = (UINT16)std::clamp(maxFallNits, 50.0f, 10000.0f);

    HRESULT hr = ctx->swapChain4->SetHDRMetaData(DXGI_HDR_METADATA_TYPE_HDR10, sizeof(meta), &meta);
    ctx->hdrMetadataSet = SUCCEEDED(hr);
    return ctx->hdrMetadataSet;
}

static void DestroyInteropTexture(HdrContext* ctx) {
    if (ctx->locked && ctx->wglDxDevice && ctx->wglDxObject) {
        ctx->wglDXUnlockObjectsNV(ctx->wglDxDevice, 1, &ctx->wglDxObject);
        ctx->locked = false;
    }
    if (ctx->wglDxDevice && ctx->wglDxObject) {
        ctx->wglDXUnregisterObjectNV(ctx->wglDxDevice, ctx->wglDxObject);
        ctx->wglDxObject = nullptr;
    }
    if (ctx->glInteropTex) {
        glDeleteTextures(1, &ctx->glInteropTex);
        ctx->glInteropTex = 0;
    }
    SafeRelease(ctx->interopTex);
}

static bool CreateInteropTexture(HdrContext* ctx, int width, int height) {
    DestroyInteropTexture(ctx);

    D3D11_TEXTURE2D_DESC td{};
    td.Width = (UINT)width;
    td.Height = (UINT)height;
    td.MipLevels = 1;
    td.ArraySize = 1;
    td.Format = DXGI_FORMAT_R10G10B10A2_UNORM;
    td.SampleDesc.Count = 1;
    td.SampleDesc.Quality = 0;
    td.Usage = D3D11_USAGE_DEFAULT;
    td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    td.CPUAccessFlags = 0;
    td.MiscFlags = 0;

    HRESULT hr = ctx->d3dDevice->CreateTexture2D(&td, nullptr, &ctx->interopTex);
    if (FAILED(hr)) {
        char buf[128];
        snprintf(buf, sizeof(buf), "CreateTexture2D(R10G10B10A2_UNORM %dx%d) failed: 0x%08lX", width, height, (unsigned long)hr);
        ctx->lastError = buf;
        return false;
    }

    glGenTextures(1, &ctx->glInteropTex);
    ctx->wglDxObject = ctx->wglDXRegisterObjectNV(
        ctx->wglDxDevice,
        ctx->interopTex,
        ctx->glInteropTex,
        GL_TEXTURE_2D,
        WGL_ACCESS_WRITE_DISCARD_NV
    );

    if (!ctx->wglDxObject) {
        ctx->wglDxObject = ctx->wglDXRegisterObjectNV(
            ctx->wglDxDevice,
            ctx->interopTex,
            ctx->glInteropTex,
            GL_TEXTURE_2D,
            WGL_ACCESS_READ_WRITE_NV
        );
    }

    if (!ctx->wglDxObject) {
        DWORD err = GetLastError();
        char buf[128];
        snprintf(buf, sizeof(buf), "wglDXRegisterObjectNV(R10G10B10A2) failed: GetLastError=%lu", (unsigned long)err);
        ctx->lastError = buf;
        glDeleteTextures(1, &ctx->glInteropTex);
        ctx->glInteropTex = 0;
        SafeRelease(ctx->interopTex);
        return false;
    }

    return true;
}

static void DestroyContext(HdrContext* ctx) {
    if (!ctx) return;
    DestroyInteropTexture(ctx);
    if (ctx->wglDxDevice && ctx->wglDXCloseDeviceNV) {
        ctx->wglDXCloseDeviceNV(ctx->wglDxDevice);
        ctx->wglDxDevice = nullptr;
    }
    if (ctx->dcompVisual) {
        ctx->dcompVisual->SetContent(nullptr);
    }
    if (ctx->dcompTarget) {
        ctx->dcompTarget->SetRoot(nullptr);
    }
    if (ctx->dcompDevice) {
        ctx->dcompDevice->Commit();
    }
    ctx->visualAttached = false;
    if (ctx->d3dContext) {
        ctx->d3dContext->ClearState();
        ctx->d3dContext->Flush();
    }
    SafeRelease(ctx->swapChain4);
    SafeRelease(ctx->swapChain3);
    SafeRelease(ctx->swapChain1);
    SafeRelease(ctx->dcompVisual);
    SafeRelease(ctx->dcompTarget);
    SafeRelease(ctx->dcompDevice);
    SafeRelease(ctx->d3dContext);
    SafeRelease(ctx->d3dDevice);
    SafeRelease(ctx->adapter);
    SafeRelease(ctx->dxgiFactory);
    delete ctx;
}

static HdrContext* InitContext(HWND hwnd, int width, int height, float peakNits) {
    if (!hwnd || width <= 0 || height <= 0) return nullptr;

    HdrContext* ctx = new HdrContext();
    ctx->hwnd = hwnd;

    if (!LoadWglInterop(ctx)) {
        fprintf(stderr, "[TrueHDR] %s\n", ctx->lastError.c_str());
        DestroyContext(ctx);
        return nullptr;
    }

    HRESULT hr = CreateDXGIFactory2(0, IID_PPV_ARGS(&ctx->dxgiFactory));
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] CreateDXGIFactory2 failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    if (!SelectAdapterForWindow(ctx, hwnd)) {
        fprintf(stderr, "[TrueHDR] %s\n", ctx->lastError.c_str());
        DestroyContext(ctx);
        return nullptr;
    }

    D3D_FEATURE_LEVEL levels[] = { D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0 };
    D3D_FEATURE_LEVEL chosenLevel{};
    UINT flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT;
    hr = D3D11CreateDevice(
        ctx->adapter,
        D3D_DRIVER_TYPE_UNKNOWN,
        nullptr,
        flags,
        levels,
        2,
        D3D11_SDK_VERSION,
        &ctx->d3dDevice,
        &chosenLevel,
        &ctx->d3dContext
    );
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] D3D11CreateDevice failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    IDXGIDevice1* dxgiDevice = nullptr;
    hr = ctx->d3dDevice->QueryInterface(IID_PPV_ARGS(&dxgiDevice));
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] QueryInterface(IDXGIDevice1) failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }
    // Keep frame latency crisp (2 frames max queued)
    dxgiDevice->SetMaximumFrameLatency(2);

    hr = DCompositionCreateDevice(dxgiDevice, IID_PPV_ARGS(&ctx->dcompDevice));
    dxgiDevice->Release();
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] DCompositionCreateDevice failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    hr = ctx->dcompDevice->CreateTargetForHwnd(hwnd, TRUE, &ctx->dcompTarget);
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] CreateTargetForHwnd failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    hr = ctx->dcompDevice->CreateVisual(&ctx->dcompVisual);
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] CreateVisual failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    DXGI_SWAP_CHAIN_DESC1 scDesc{};
    scDesc.Width = (UINT)width;
    scDesc.Height = (UINT)height;
    scDesc.Format = DXGI_FORMAT_R10G10B10A2_UNORM;
    scDesc.Stereo = FALSE;
    scDesc.SampleDesc.Count = 1;
    scDesc.SampleDesc.Quality = 0;
    scDesc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    scDesc.BufferCount = 3;
    scDesc.Scaling = DXGI_SCALING_STRETCH;
    scDesc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
    scDesc.AlphaMode = DXGI_ALPHA_MODE_IGNORE;
    scDesc.Flags = 0;

    hr = ctx->dxgiFactory->CreateSwapChainForComposition(
        ctx->d3dDevice,
        &scDesc,
        nullptr,
        &ctx->swapChain1
    );
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] CreateSwapChainForComposition failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    hr = ctx->swapChain1->QueryInterface(IID_PPV_ARGS(&ctx->swapChain3));
    if (SUCCEEDED(hr) && ctx->swapChain3) {
        UINT csSupport = 0;
        if (SUCCEEDED(ctx->swapChain3->CheckColorSpaceSupport(DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020, &csSupport)) &&
            (csSupport & DXGI_SWAP_CHAIN_COLOR_SPACE_SUPPORT_FLAG_PRESENT)) {
            hr = ctx->swapChain3->SetColorSpace1(DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020);
            ctx->hdrColorSpaceSet = SUCCEEDED(hr);
        }
    }

    if (!ctx->hdrColorSpaceSet) {
        fprintf(stderr, "[TrueHDR] SwapChain failed to set DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020\n");
        DestroyContext(ctx);
        return nullptr;
    }

    if (SUCCEEDED(ctx->swapChain1->QueryInterface(IID_PPV_ARGS(&ctx->swapChain4))) && ctx->swapChain4) {
        ApplyHdr10Metadata(ctx, peakNits, std::min(400.0f, peakNits * 0.4f), peakNits);
    }

    hr = ctx->dcompTarget->SetRoot(ctx->dcompVisual);
    if (FAILED(hr)) {
        fprintf(stderr, "[TrueHDR] dcompTarget->SetRoot failed: 0x%08lX\n", (unsigned long)hr);
        DestroyContext(ctx);
        return nullptr;
    }

    ctx->wglDxDevice = ctx->wglDXOpenDeviceNV(ctx->d3dDevice);
    if (!ctx->wglDxDevice) {
        fprintf(stderr, "[TrueHDR] wglDXOpenDeviceNV failed: GetLastError=%lu\n", (unsigned long)GetLastError());
        DestroyContext(ctx);
        return nullptr;
    }

    if (!CreateInteropTexture(ctx, width, height)) {
        fprintf(stderr, "[TrueHDR] %s\n", ctx->lastError.c_str());
        DestroyContext(ctx);
        return nullptr;
    }

    ctx->width = width;
    ctx->height = height;
    SetVisualAttached(ctx, true);
    return ctx;
}

static bool ResizeContext(HdrContext* ctx, int width, int height) {
    if (!ctx || ctx->deviceLost || width <= 0 || height <= 0) return false;
    // Only skip resize when both dimensions match AND the interop object is healthy
    if (width == ctx->width && height == ctx->height && ctx->wglDxObject != nullptr) return true;

    DestroyInteropTexture(ctx);
    ctx->d3dContext->ClearState();
    ctx->d3dContext->Flush();

    HRESULT hr = ctx->swapChain1->ResizeBuffers(
        3,
        (UINT)width,
        (UINT)height,
        DXGI_FORMAT_R10G10B10A2_UNORM,
        0
    );
    if (FAILED(hr)) {
        if (hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET) {
            ctx->deviceLost = true;
        }
        SetVisualAttached(ctx, false);
        char buf[128];
        snprintf(buf, sizeof(buf), "ResizeBuffers(%dx%d) failed: 0x%08lX", width, height, (unsigned long)hr);
        ctx->lastError = buf;
        return false;
    }

    if (ctx->swapChain3) {
        HRESULT csHr = ctx->swapChain3->SetColorSpace1(DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020);
        ctx->hdrColorSpaceSet = SUCCEEDED(csHr);
    }

    if (!CreateInteropTexture(ctx, width, height)) {
        SetVisualAttached(ctx, false);
        return false;
    }

    // Commit new dimensions only after interop texture creation succeeds
    ctx->width = width;
    ctx->height = height;
    ctx->dcompDevice->Commit();
    return true;
}

static GLuint BeginFrame(HdrContext* ctx) {
    if (!ctx || ctx->deviceLost || !ctx->wglDxDevice || !ctx->wglDxObject) return 0;
    if (!ctx->locked) {
        if (!ctx->wglDXLockObjectsNV(ctx->wglDxDevice, 1, &ctx->wglDxObject)) {
            SetVisualAttached(ctx, false);
            return 0;
        }
        ctx->locked = true;
    }
    return ctx->glInteropTex;
}

static bool PresentFrame(HdrContext* ctx, int syncInterval) {
    if (!ctx || ctx->deviceLost || !ctx->swapChain1 || !ctx->interopTex) return false;
    if (ctx->locked) {
        BOOL unlocked = ctx->wglDXUnlockObjectsNV(ctx->wglDxDevice, 1, &ctx->wglDxObject);
        ctx->locked = false;
        if (!unlocked) {
            SetVisualAttached(ctx, false);
            return false;
        }
    }

    ID3D11Texture2D* backBuffer = nullptr;
    HRESULT hr = ctx->swapChain1->GetBuffer(0, IID_PPV_ARGS(&backBuffer));
    if (FAILED(hr) || !backBuffer) {
        if (hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET) {
            ctx->deviceLost = true;
        }
        SetVisualAttached(ctx, false);
        return false;
    }

    ctx->d3dContext->CopyResource(backBuffer, ctx->interopTex);
    backBuffer->Release();

    UINT si = (syncInterval > 0) ? 1u : 0u;
    hr = ctx->swapChain1->Present(si, 0);
    if (hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET) {
        ctx->deviceLost = true;
        SetVisualAttached(ctx, false);
        return false;
    }
    if (FAILED(hr)) {
        SetVisualAttached(ctx, false);
        return false;
    }
    return true;
}

static bool NeedsDisplayReinit(HdrContext* ctx) {
    if (!ctx) return false;
    if (ctx->deviceLost) return true;
    if (ctx->dxgiFactory && !ctx->dxgiFactory->IsCurrent()) return true;
    if (ctx->hwnd) {
        HMONITOR mon = MonitorFromWindow(ctx->hwnd, MONITOR_DEFAULTTONEAREST);
        if (mon != ctx->currentMonitor) return true;
    }
    return false;
}

static std::string BuildStatusString(HdrContext* ctx) {
    if (!ctx) return "HDR Bridge: Inactive";
    std::ostringstream ss;
    ss << "GPU=" << ctx->adapterName
       << " | Display=" << ctx->outputName
       << " (" << ctx->outputBitsPerColor << "bpc, DXGI_CS=" << ctx->outputColorSpace
       << ", Min=" << ctx->outputMinLum << "nit, Max=" << ctx->outputMaxLum
       << "nit, MaxFF=" << ctx->outputMaxFFLum << "nit)"
       << " | SwapChain=" << ctx->width << "x" << ctx->height
       << " R10G10B10A2_UNORM"
       << " | PQ_Rec2020=" << ((ctx->hdrColorSpaceSet && !ctx->deviceLost) ? "ACTIVE" : "FAILED")
       << " | HDR10_Meta=" << (ctx->hdrMetadataSet ? "SET" : "UNSET");
    return ss.str();
}

// ======================= JNI EXPORTS =======================
extern "C" {

JNIEXPORT jlong JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeInit(
    JNIEnv*, jclass, jlong hwndVal, jint width, jint height, jfloat peakNits)
{
    HdrContext* ctx = InitContext((HWND)(uintptr_t)hwndVal, (int)width, (int)height, (float)peakNits);
    return (jlong)(uintptr_t)ctx;
}

JNIEXPORT jboolean JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeResize(
    JNIEnv*, jclass, jlong ctxPtr, jint width, jint height)
{
    return ResizeContext((HdrContext*)(uintptr_t)ctxPtr, (int)width, (int)height) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeBeginFrame(
    JNIEnv*, jclass, jlong ctxPtr)
{
    return (jint)BeginFrame((HdrContext*)(uintptr_t)ctxPtr);
}

JNIEXPORT jboolean JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativePresent(
    JNIEnv*, jclass, jlong ctxPtr, jint syncInterval)
{
    return PresentFrame((HdrContext*)(uintptr_t)ctxPtr, (int)syncInterval) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeSetMetadata(
    JNIEnv*, jclass, jlong ctxPtr, jfloat maxCll, jfloat maxFall, jfloat maxMastering)
{
    HdrContext* ctx = (HdrContext*)(uintptr_t)ctxPtr;
    if (ctx && !ctx->deviceLost) {
        ApplyHdr10Metadata(ctx, (float)maxCll, (float)maxFall, (float)maxMastering);
    }
}

JNIEXPORT void JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeDestroy(
    JNIEnv*, jclass, jlong ctxPtr)
{
    DestroyContext((HdrContext*)(uintptr_t)ctxPtr);
}

JNIEXPORT jstring JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeGetStatus(
    JNIEnv* env, jclass, jlong ctxPtr)
{
    std::string s = BuildStatusString((HdrContext*)(uintptr_t)ctxPtr);
    return env->NewStringUTF(s.c_str());
}

JNIEXPORT jfloat JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeGetMonitorMaxNits(
    JNIEnv*, jclass, jlong ctxPtr)
{
    HdrContext* ctx = (HdrContext*)(uintptr_t)ctxPtr;
    return ctx ? (jfloat)ctx->outputMaxLum : 1000.0f;
}

JNIEXPORT jboolean JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeIsHdrActive(
    JNIEnv*, jclass, jlong ctxPtr)
{
    HdrContext* ctx = (HdrContext*)(uintptr_t)ctxPtr;
    return (ctx && !ctx->deviceLost && ctx->hdrColorSpaceSet && ctx->wglDxObject != nullptr
            && ctx->outputColorSpace == (int)DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020)
            ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeSetVisible(
    JNIEnv*, jclass, jlong ctxPtr, jboolean visible)
{
    HdrContext* ctx = (HdrContext*)(uintptr_t)ctxPtr;
    if (!ctx) return;
    SetVisualAttached(ctx, visible == JNI_TRUE && !ctx->deviceLost);
}

JNIEXPORT jboolean JNICALL Java_com_truehdr_nativebridge_HdrDxgiNative_nativeNeedsReinit(
    JNIEnv*, jclass, jlong ctxPtr)
{
    return NeedsDisplayReinit((HdrContext*)(uintptr_t)ctxPtr) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"

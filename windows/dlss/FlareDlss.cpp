#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <GL/gl.h>
#include <d3d11_4.h>
#include <d3d12.h>
#include <dxgi1_5.h>
#include <d3dcompiler.h>
#include <wrl/client.h>
#include <sl.h>
#include <sl_dlss_g.h>
#include <sl_pcl.h>
#include <sl_reflex.h>
#include <algorithm>
#include <cmath>
#include <filesystem>
#include <memory>
#include <stdexcept>
#include <string>
#include <type_traits>
#include "FlareDlssMotion.h"

using Microsoft::WRL::ComPtr;

namespace {
constexpr auto colorFormat = DXGI_FORMAT_R8G8B8A8_UNORM;
constexpr auto motionFormat = DXGI_FORMAT_R16G16_FLOAT;
constexpr auto depthFormat = DXGI_FORMAT_R32_FLOAT;
constexpr auto shaderRead = D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE;
constexpr UINT bufferCount = 2;
constexpr GLenum readFramebuffer = 0x8CA8, drawFramebuffer = 0x8CA9;
constexpr GLenum readBinding = 0x8CAA, drawBinding = 0x8CA6;
constexpr GLenum colorAttachment = 0x8CE0, framebufferComplete = 0x8CD5;

thread_local std::string lastError;

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

void check(HRESULT result, const char* message) {
    if (FAILED(result)) throw std::runtime_error(std::string(message) + " (HRESULT " + std::to_string(result) + ")");
}

void checkSl(sl::Result result, const char* message) {
    if (result != sl::Result::eOk)
        throw std::runtime_error(std::string(message) + " (Streamline " + std::to_string(static_cast<int>(result)) + ")");
}

template<typename T> T* load(HMODULE library, const char* name) {
    auto address = GetProcAddress(library, name);
    require(address != nullptr, name);
    return reinterpret_cast<T*>(address);
}

template<typename T> T loadGl(const char* name) {
    auto address = wglGetProcAddress(name);
    auto value = reinterpret_cast<intptr_t>(address);
    require(value > 3 || value < -1, name);
    return reinterpret_cast<T>(address);
}

struct Handle {
    HANDLE value{};
    ~Handle() { if (value) CloseHandle(value); }
};

struct Streamline {
    HMODULE library{};
    bool initialized{};
    PFun_slShutdown* shutdown{};
    PFun_slSetD3DDevice* setDevice{};
    PFun_slGetFeatureFunction* getFeature{};
    PFun_slGetNewFrameToken* newFrame{};
    PFun_slSetConstants* setConstants{};
    PFun_slSetTagForFrame* tag{};
    PFun_slDLSSGSetOptions* generation{};
    PFun_slDLSSGGetState* generationState{};
    PFun_slReflexSetOptions* reflex{};
    PFun_slReflexSleep* sleep{};
    PFun_slPCLSetMarker* marker{};
    sl::ViewportHandle viewport{0};
    UINT minimumSize{};

    ~Streamline() { close(); }

    void close() noexcept {
        if (initialized) shutdown();
        initialized = false;
        if (library) FreeLibrary(library);
        library = nullptr;
    }

    bool open(const std::filesystem::path& path, LUID luid) {
        auto plugin = path / L"sl.interposer.dll";
        library = LoadLibraryExW(plugin.c_str(), nullptr, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
        require(library, "Could not load the packaged NVIDIA Streamline runtime");
        auto init = load<PFun_slInit>(library, "slInit");
        shutdown = load<PFun_slShutdown>(library, "slShutdown");
        const sl::Feature features[] = {sl::kFeatureDLSS_G, sl::kFeatureReflex, sl::kFeaturePCL};
        const wchar_t* paths[] = {path.c_str()};
        sl::Preferences preferences{};
        preferences.pathsToPlugins = paths;
        preferences.numPathsToPlugins = 1;
        preferences.featuresToLoad = features;
        preferences.numFeaturesToLoad = _countof(features);
        preferences.engineVersion = "Mindustry 160.8";
        preferences.projectId = "15d452ff-0ea9-4ec9-9a24-0ae3527d4b83";
        preferences.flags = sl::PreferenceFlags::eDisableCLStateTracking | sl::PreferenceFlags::eUseFrameBasedResourceTagging;
        preferences.renderAPI = sl::RenderAPI::eD3D12;
        checkSl(init(preferences, sl::kSDKVersion), "Could not initialize NVIDIA Streamline");
        initialized = true;
        auto supported = load<PFun_slIsFeatureSupported>(library, "slIsFeatureSupported");
        sl::AdapterInfo adapter{};
        adapter.deviceLUID = reinterpret_cast<uint8_t*>(&luid);
        adapter.deviceLUIDSizeInBytes = sizeof(luid);
        auto result = supported(sl::kFeatureDLSS_G, adapter);
        if (result == sl::Result::eErrorOSDisabledHWS || result == sl::Result::eErrorDriverOutOfDate ||
            result == sl::Result::eErrorOSOutOfDate || result == sl::Result::eErrorNoSupportedAdapterFound ||
            result == sl::Result::eErrorAdapterNotSupported || result == sl::Result::eErrorFeatureNotSupported) {
            return false;
        }
        checkSl(result, "Could not query DLSS Frame Generation support");
        result = supported(sl::kFeatureReflex, adapter);
        if (result != sl::Result::eOk) return false;
        setDevice = load<PFun_slSetD3DDevice>(library, "slSetD3DDevice");
        getFeature = load<PFun_slGetFeatureFunction>(library, "slGetFeatureFunction");
        newFrame = load<PFun_slGetNewFrameToken>(library, "slGetNewFrameToken");
        setConstants = load<PFun_slSetConstants>(library, "slSetConstants");
        tag = load<PFun_slSetTagForFrame>(library, "slSetTagForFrame");
        return true;
    }

    template<typename T> T* feature(sl::Feature id, const char* name) {
        void* out{};
        checkSl(getFeature(id, name, out), name);
        require(out, name);
        return reinterpret_cast<T*>(out);
    }

    void connect(ID3D12Device* device) {
        checkSl(setDevice(device), "Could not attach Streamline to the D3D12 device");
        generation = feature<PFun_slDLSSGSetOptions>(sl::kFeatureDLSS_G, "slDLSSGSetOptions");
        generationState = feature<PFun_slDLSSGGetState>(sl::kFeatureDLSS_G, "slDLSSGGetState");
        reflex = feature<PFun_slReflexSetOptions>(sl::kFeatureReflex, "slReflexSetOptions");
        sleep = feature<PFun_slReflexSleep>(sl::kFeatureReflex, "slReflexSleep");
        marker = feature<PFun_slPCLSetMarker>(sl::kFeaturePCL, "slPCLSetMarker");
        sl::DLSSGState state{};
        checkSl(generationState(viewport, state, nullptr), "Could not read the available DLSS modes");
        require(state.numFramesToGenerateMax >= 1, "DLSS Frame Generation is unavailable");
        minimumSize = state.minWidthOrHeight;
    }

    void setEnabled(bool enabled) {
        sl::ReflexOptions latency{};
        latency.mode = enabled ? sl::ReflexMode::eLowLatency : sl::ReflexMode::eOff;
        checkSl(reflex(latency), "Could not set NVIDIA Reflex options");

        sl::DLSSGOptions options{};
        options.mode = enabled ? sl::DLSSGMode::eOn : sl::DLSSGMode::eOff;
        options.numFramesToGenerate = 1;
        options.numBackBuffers = bufferCount;
        checkSl(generation(viewport, options), "Could not set DLSS Frame Generation options");
    }
};

struct GlInterop {
    decltype(loadGl<void (APIENTRY*)(GLsizei, GLuint*)>("")) genFramebuffers{};
    decltype(loadGl<void (APIENTRY*)(GLsizei, const GLuint*)>("")) deleteFramebuffers{};
    decltype(loadGl<void (APIENTRY*)(GLenum, GLuint)>("")) bindFramebuffer{};
    decltype(loadGl<void (APIENTRY*)(GLenum, GLenum, GLenum, GLuint, GLint)>("")) attach{};
    decltype(loadGl<GLenum (APIENTRY*)(GLenum)>("")) status{};
    decltype(loadGl<void (APIENTRY*)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum)>("")) blit{};
    decltype(loadGl<HANDLE (WINAPI*)(void*)>("")) openDevice{};
    decltype(loadGl<BOOL (WINAPI*)(HANDLE)>("")) closeDevice{};
    decltype(loadGl<HANDLE (WINAPI*)(HANDLE, void*, GLuint, GLenum, GLenum)>("")) registerObject{};
    decltype(loadGl<BOOL (WINAPI*)(HANDLE, HANDLE)>("")) unregisterObject{};
    decltype(loadGl<BOOL (WINAPI*)(HANDLE, GLint, HANDLE*)>("")) lock{};
    decltype(loadGl<BOOL (WINAPI*)(HANDLE, GLint, HANDLE*)>("")) unlock{};
    HANDLE device{};

    void open(ID3D11Device* d3d11) {
        genFramebuffers = loadGl<decltype(genFramebuffers)>("glGenFramebuffers");
        deleteFramebuffers = loadGl<decltype(deleteFramebuffers)>("glDeleteFramebuffers");
        bindFramebuffer = loadGl<decltype(bindFramebuffer)>("glBindFramebuffer");
        attach = loadGl<decltype(attach)>("glFramebufferTexture2D");
        status = loadGl<decltype(status)>("glCheckFramebufferStatus");
        blit = loadGl<decltype(blit)>("glBlitFramebuffer");
        openDevice = loadGl<decltype(openDevice)>("wglDXOpenDeviceNV");
        closeDevice = loadGl<decltype(closeDevice)>("wglDXCloseDeviceNV");
        registerObject = loadGl<decltype(registerObject)>("wglDXRegisterObjectNV");
        unregisterObject = loadGl<decltype(unregisterObject)>("wglDXUnregisterObjectNV");
        lock = loadGl<decltype(lock)>("wglDXLockObjectsNV");
        unlock = loadGl<decltype(unlock)>("wglDXUnlockObjectsNV");
        device = openDevice(d3d11);
        require(device, "Could not open OpenGL/D3D11 texture interop");
    }

    ~GlInterop() { if (device) closeDevice(device); }
};

ComPtr<ID3D12Resource> texture12(ID3D12Device* device, UINT w, UINT h, DXGI_FORMAT format,
    D3D12_RESOURCE_FLAGS flags, D3D12_RESOURCE_STATES state, D3D12_HEAP_FLAGS heapFlags = D3D12_HEAP_FLAG_NONE) {
    D3D12_HEAP_PROPERTIES heap{D3D12_HEAP_TYPE_DEFAULT};
    heap.CreationNodeMask = heap.VisibleNodeMask = 1;
    D3D12_RESOURCE_DESC image{};
    image.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    image.Width = w;
    image.Height = h;
    image.DepthOrArraySize = image.MipLevels = 1;
    image.Format = format;
    image.SampleDesc.Count = 1;
    image.Flags = flags;
    ComPtr<ID3D12Resource> resource;
    check(device->CreateCommittedResource(&heap, heapFlags, &image, state, nullptr, IID_PPV_ARGS(&resource)),
        "Could not create D3D12 texture");
    return resource;
}

struct Capture {
    ComPtr<ID3D12Resource> shared12;
    ComPtr<ID3D11Texture2D> shared11, glTexture;
    GLuint texture{}, framebuffer{};
    HANDLE object{};
    bool attached{};

    void allocate(GlInterop& gl, ID3D11Device5* device11, ID3D12Device* device12, UINT width, UINT height) {
        shared12 = texture12(device12, width, height, colorFormat,
            D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET | D3D12_RESOURCE_FLAG_ALLOW_SIMULTANEOUS_ACCESS,
            D3D12_RESOURCE_STATE_COMMON, D3D12_HEAP_FLAG_SHARED);
        Handle share;
        check(device12->CreateSharedHandle(shared12.Get(), nullptr, GENERIC_ALL, nullptr, &share.value),
            "Could not share D3D12 capture texture");
        check(device11->OpenSharedResource1(share.value, IID_PPV_ARGS(&shared11)),
            "Could not open D3D12 capture texture in D3D11");

        D3D11_TEXTURE2D_DESC image{};
        image.Width = width;
        image.Height = height;
        image.MipLevels = image.ArraySize = 1;
        image.Format = colorFormat;
        image.SampleDesc.Count = 1;
        image.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        check(device11->CreateTexture2D(&image, nullptr, &glTexture), "Could not create WGL capture texture");
        glGenTextures(1, &texture);
        object = gl.registerObject(gl.device, glTexture.Get(), texture, GL_TEXTURE_2D, 0x0002); // WGL_ACCESS_WRITE_DISCARD_NV
        require(object, "The driver rejected WGL capture texture registration");
        gl.genFramebuffers(1, &framebuffer);
    }

    void copy(GlInterop& gl, ID3D11DeviceContext4* context, UINT width, UINT height) {
        GLint source{}, destination{};
        glGetIntegerv(readBinding, &source);
        glGetIntegerv(drawBinding, &destination);
        require(gl.lock(gl.device, 1, &object), "Could not lock WGL capture texture");

        gl.bindFramebuffer(drawFramebuffer, framebuffer);
        if (!attached) {
            gl.attach(drawFramebuffer, colorAttachment, GL_TEXTURE_2D, texture, 0);
            attached = gl.status(drawFramebuffer) == framebufferComplete;
        }
        if (attached) {
            bool scissor = glIsEnabled(GL_SCISSOR_TEST) == GL_TRUE;
            if (scissor) glDisable(GL_SCISSOR_TEST);
            gl.blit(0, height, width, 0, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            if (scissor) glEnable(GL_SCISSOR_TEST);
        }
        // Raw GL calls restore Arc's framebuffer bindings before returning.
        gl.bindFramebuffer(readFramebuffer, source);
        gl.bindFramebuffer(drawFramebuffer, destination);
        bool unlocked = gl.unlock(gl.device, 1, &object);
        require(attached && unlocked, "Could not capture the OpenGL framebuffer");
        require(glGetError() == GL_NO_ERROR, "OpenGL framebuffer capture failed");
        context->CopyResource(shared11.Get(), glTexture.Get());
    }

    void release(GlInterop& gl) noexcept {
        if (framebuffer) gl.deleteFramebuffers(1, &framebuffer);
        if (object) gl.unregisterObject(gl.device, object);
        if (texture) glDeleteTextures(1, &texture);
        *this = {};
    }
};

struct Camera { float x{}, y{}, width{}, height{}; };

sl::float4x4 affine(float sx, float sy, float sz, float x, float y, float z) {
    sl::float4x4 out{};
    out.setRow(0, {sx, 0, 0, 0});
    out.setRow(1, {0, sy, 0, 0});
    out.setRow(2, {0, 0, sz, 0});
    out.setRow(3, {x, y, z, 1});
    return out;
}

void transition(ID3D12GraphicsCommandList* commands, ID3D12Resource* resource,
    D3D12_RESOURCE_STATES before, D3D12_RESOURCE_STATES after) {
    D3D12_RESOURCE_BARRIER barrier{};
    barrier.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    barrier.Transition = {resource, D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES, before, after};
    commands->ResourceBarrier(1, &barrier);
}

struct Presenter {
    Streamline streamline;
    ComPtr<IDXGIFactory4> factory;
    ComPtr<ID3D12Device> device;
    ComPtr<ID3D11Device5> device11;
    ComPtr<ID3D11DeviceContext4> context11;
    ComPtr<ID3D12CommandQueue> queue;
    ComPtr<ID3D12CommandAllocator> allocator;
    ComPtr<ID3D12GraphicsCommandList> commands;
    ComPtr<ID3D12Fence> transferFence, presentFence;
    ComPtr<ID3D11Fence> transferFence11;
    Handle readyEvent;
    GlInterop gl;
    Capture world, finalColor;
    ComPtr<IDXGISwapChain3> swapchain;
    ComPtr<ID3D12Resource> backbuffers[bufferCount];
    ComPtr<ID3D12Resource> current, previous, motion, depth;
    ComPtr<ID3D12DescriptorHeap> descriptors;
    ComPtr<ID3D12RootSignature> rootSignature;
    ComPtr<ID3D12PipelineState> motionPipeline;
    HWND parent{}, surface{};
    bool haveHistory{}, frameStarted{}, captured{}, shown{}, generationOn{}, tearing{};
    UINT width{}, height{}, motionWidth{}, motionHeight{};
    uint64_t gpuFrame{}, captureFrame{};
    Camera camera{}, previousCamera{};
    sl::FrameToken* token{};

    ~Presenter() {
        stop();
        streamline.close();
    }

    bool open(const std::filesystem::path& runtime) {
        parent = WindowFromDC(wglGetCurrentDC());
        require(parent, "Could not locate the OpenGL game window");
        LUID luid{};
        glGetError();
        loadGl<void (APIENTRY*)(GLenum, GLubyte*)>("glGetUnsignedBytevEXT")(0x9599, reinterpret_cast<GLubyte*>(&luid));
        require(glGetError() == GL_NO_ERROR, "Could not identify the OpenGL adapter");
        decltype(&CreateDXGIFactory2) createFactory = &CreateDXGIFactory2;
        decltype(&D3D12CreateDevice) createDevice = &D3D12CreateDevice;
#ifndef FLARE_D3D12_TEST
        if (!streamline.open(runtime, luid)) return false;
        createFactory = load<std::remove_pointer_t<decltype(createFactory)>>(streamline.library, "CreateDXGIFactory2");
        createDevice = load<std::remove_pointer_t<decltype(createDevice)>>(streamline.library, "D3D12CreateDevice");
#endif
        check(createFactory(0, IID_PPV_ARGS(&factory)), "Could not create DXGI factory");
        ComPtr<IDXGIAdapter1> adapter;
        check(factory->EnumAdapterByLuid(luid, IID_PPV_ARGS(&adapter)), "OpenGL adapter is unavailable to DXGI");
        check(createDevice(adapter.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&device)), "Could not create the D3D12 device");
        if (streamline.initialized) streamline.connect(device.Get());

        ComPtr<ID3D11Device> base11;
        ComPtr<ID3D11DeviceContext> baseContext;
        check(D3D11CreateDevice(adapter.Get(), D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
            nullptr, 0, D3D11_SDK_VERSION, &base11, nullptr, &baseContext), "Could not create D3D11 on the same GPU");
        check(base11.As(&device11), "D3D11 shared fences are unavailable");
        check(baseContext.As(&context11), "D3D11 shared fence commands are unavailable");
        gl.open(base11.Get());

        D3D12_COMMAND_QUEUE_DESC queueDescription{};
        queueDescription.Type = D3D12_COMMAND_LIST_TYPE_DIRECT;
        check(device->CreateCommandQueue(&queueDescription, IID_PPV_ARGS(&queue)), "Could not create a D3D12 command queue");
        check(device->CreateCommandAllocator(queueDescription.Type, IID_PPV_ARGS(&allocator)), "Could not create a D3D12 command allocator");
        check(device->CreateCommandList(0, queueDescription.Type, allocator.Get(), nullptr, IID_PPV_ARGS(&commands)),
            "Could not create a D3D12 command list");
        check(commands->Close(), "Could not close the initial command list");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&transferFence)), "Could not create the GL handoff fence");
        Handle fence;
        check(device->CreateSharedHandle(transferFence.Get(), nullptr, GENERIC_ALL, nullptr, &fence.value),
            "Could not export the GL handoff fence");
        check(device11->OpenSharedFence(fence.value, IID_PPV_ARGS(&transferFence11)), "Could not import the GL handoff fence");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&presentFence)), "Could not create the frame fence");
        readyEvent.value = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        require(readyEvent.value, "Could not create the frame fence event");
        makeMotionPipeline();

        ComPtr<IDXGIFactory5> factory5;
        BOOL allowed{};
        tearing = SUCCEEDED(factory.As(&factory5)) &&
            SUCCEEDED(factory5->CheckFeatureSupport(DXGI_FEATURE_PRESENT_ALLOW_TEARING, &allowed, sizeof(allowed))) && allowed;
        return true;
    }

    void makeMotionPipeline() {
        ComPtr<ID3DBlob> bytecode, errors, signature;
        auto built = D3DCompile(flareMotionSource, sizeof(flareMotionSource) - 1, "motion.hlsl", nullptr, nullptr, "main", "cs_5_1",
            D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &bytecode, &errors);
        if (FAILED(built) && errors) throw std::runtime_error(static_cast<const char*>(errors->GetBufferPointer()));
        check(built, "Could not compile the motion estimation shader");

        D3D12_DESCRIPTOR_RANGE ranges[2]{};
        ranges[0] = {D3D12_DESCRIPTOR_RANGE_TYPE_SRV, 2, 0, 0, 0};
        ranges[1] = {D3D12_DESCRIPTOR_RANGE_TYPE_UAV, 2, 0, 0, 2};
        D3D12_ROOT_PARAMETER parameters[2]{};
        parameters[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        parameters[0].DescriptorTable = {2, ranges};
        parameters[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        parameters[1].Constants = {0, 0, 9};
        D3D12_ROOT_SIGNATURE_DESC description{};
        description.NumParameters = 2;
        description.pParameters = parameters;
        check(D3D12SerializeRootSignature(&description, D3D_ROOT_SIGNATURE_VERSION_1, &signature, nullptr),
            "Could not serialize the motion shader root signature");
        check(device->CreateRootSignature(0, signature->GetBufferPointer(), signature->GetBufferSize(),
            IID_PPV_ARGS(&rootSignature)), "Could not create the motion shader root signature");
        D3D12_COMPUTE_PIPELINE_STATE_DESC pipeline{};
        pipeline.pRootSignature = rootSignature.Get();
        pipeline.CS = {bytecode->GetBufferPointer(), bytecode->GetBufferSize()};
        check(device->CreateComputePipelineState(&pipeline, IID_PPV_ARGS(&motionPipeline)), "Could not create the motion shader pipeline");
    }

    void waitForGpu() {
        if (gpuFrame == 0) return;
        auto completed = presentFence->GetCompletedValue();
        require(completed != UINT64_MAX, "D3D12 device removed");
        if (completed >= gpuFrame) return;
        check(presentFence->SetEventOnCompletion(gpuFrame, readyEvent.value), "Could not wait for D3D12 work");
        require(WaitForSingleObject(readyEvent.value, 1000) == WAIT_OBJECT_0, "Timed out waiting for D3D12 work");
    }

    void allocateTargets() {
        world.allocate(gl, device11.Get(), device.Get(), width, height);
        finalColor.allocate(gl, device11.Get(), device.Get(), width, height);
        current = texture12(device.Get(), width, height, colorFormat, D3D12_RESOURCE_FLAG_NONE, shaderRead);
        previous = texture12(device.Get(), width, height, colorFormat, D3D12_RESOURCE_FLAG_NONE, shaderRead);
        motionWidth = (width + 1) / 2;
        motionHeight = (height + 1) / 2;
        motion = texture12(device.Get(), motionWidth, motionHeight, motionFormat, D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS, shaderRead);
        depth = texture12(device.Get(), motionWidth, motionHeight, depthFormat, D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS, shaderRead);

        D3D12_DESCRIPTOR_HEAP_DESC heap{};
        heap.Type = D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV;
        heap.NumDescriptors = 4;
        heap.Flags = D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE;
        check(device->CreateDescriptorHeap(&heap, IID_PPV_ARGS(&descriptors)), "Could not allocate motion shader descriptors");
        auto descriptorSize = device->GetDescriptorHandleIncrementSize(heap.Type);
        auto next = descriptors->GetCPUDescriptorHandleForHeapStart();
        D3D12_SHADER_RESOURCE_VIEW_DESC srv{};
        srv.Format = colorFormat;
        srv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
        srv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
        srv.Texture2D.MipLevels = 1;
        device->CreateShaderResourceView(current.Get(), &srv, next);
        next.ptr += descriptorSize;
        device->CreateShaderResourceView(previous.Get(), &srv, next);
        next.ptr += descriptorSize;
        D3D12_UNORDERED_ACCESS_VIEW_DESC uav{};
        uav.ViewDimension = D3D12_UAV_DIMENSION_TEXTURE2D;
        uav.Format = motionFormat;
        device->CreateUnorderedAccessView(motion.Get(), nullptr, &uav, next);
        next.ptr += descriptorSize;
        uav.Format = depthFormat;
        device->CreateUnorderedAccessView(depth.Get(), nullptr, &uav, next);
    }

    void openSurface(UINT w, UINT h) {
        width = w;
        height = h;
        surface = CreateWindowExW(WS_EX_NOACTIVATE | WS_EX_TRANSPARENT, L"STATIC", L"",
            WS_CHILD | WS_DISABLED | WS_CLIPSIBLINGS, 0, 0, width, height, parent, nullptr, nullptr, nullptr);
        require(surface, "Could not create the D3D12 game presentation surface");
        allocateTargets();

        if (streamline.initialized) {
            generationOn = true;
            streamline.setEnabled(true);
        }
        DXGI_SWAP_CHAIN_DESC1 description{};
        description.Width = width;
        description.Height = height;
        description.Format = colorFormat;
        description.SampleDesc.Count = 1;
        description.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        description.BufferCount = bufferCount;
        description.Scaling = DXGI_SCALING_STRETCH;
        description.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
        description.AlphaMode = DXGI_ALPHA_MODE_IGNORE;
        description.Flags = tearing ? DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING : 0;
        ComPtr<IDXGISwapChain1> chain;
        check(factory->CreateSwapChainForHwnd(queue.Get(), surface, &description, nullptr, nullptr, &chain),
            "Could not create an interposed D3D12 swapchain");
        check(chain.As(&swapchain), "Could not open DXGI swapchain backbuffers");
        for (UINT i = 0; i < bufferCount; i++)
            check(swapchain->GetBuffer(i, IID_PPV_ARGS(&backbuffers[i])), "Could not get a D3D12 backbuffer");
    }

    bool start(UINT w, UINT h) {
        frameStarted = captured = false;
        RECT client{};
        if (!GetClientRect(parent, &client) || IsIconic(parent) || !w || !h ||
            w < streamline.minimumSize || h < streamline.minimumSize ||
            static_cast<UINT>(client.right) != w || static_cast<UINT>(client.bottom) != h) {
            stop();
            return false;
        }
        if (width != w || height != h) {
            stop();
            openSurface(w, h);
        }
        waitForGpu();
        if (streamline.initialized) {
            checkSl(streamline.newFrame(token, nullptr), "Could not acquire a Streamline frame token");
            checkSl(streamline.sleep(*token), "Could not pace the frame with NVIDIA Reflex");
            mark(sl::PCLMarker::eSimulationStart);
        }
        frameStarted = true;
        return true;
    }

    void mark(sl::PCLMarker event) {
        if (token) checkSl(streamline.marker(event, *token), "Could not mark a NVIDIA Reflex frame event");
    }

    void captureWorld(Camera value) {
        if (!frameStarted) return;
        require(std::isfinite(value.x) && std::isfinite(value.y) && std::isfinite(value.width) &&
            std::isfinite(value.height) && value.width > 0 && value.height > 0, "Invalid orthographic camera");
        camera = value;
        world.copy(gl, context11.Get(), width, height);
        captured = true;
    }

    bool submit() {
        if (!frameStarted || !captured) {
            stop();
            return false;
        }
        frameStarted = false;
        finalColor.copy(gl, context11.Get(), width, height);
        check(context11->Signal(transferFence11.Get(), ++captureFrame), "Could not signal frame handoff");
        context11->Flush();
        check(queue->Wait(transferFence.Get(), captureFrame), "Could not wait for OpenGL captures");

        check(allocator->Reset(), "Could not reset the frame allocator");
        check(commands->Reset(allocator.Get(), nullptr), "Could not reset the frame command list");
        UINT back = swapchain->GetCurrentBackBufferIndex();
        transition(commands.Get(), current.Get(), shaderRead, D3D12_RESOURCE_STATE_COPY_DEST);
        commands->CopyResource(current.Get(), world.shared12.Get());
        transition(commands.Get(), current.Get(), D3D12_RESOURCE_STATE_COPY_DEST, shaderRead);
        transition(commands.Get(), backbuffers[back].Get(), D3D12_RESOURCE_STATE_PRESENT, D3D12_RESOURCE_STATE_COPY_DEST);
        commands->CopyResource(backbuffers[back].Get(), finalColor.shared12.Get());
        transition(commands.Get(), backbuffers[back].Get(), D3D12_RESOURCE_STATE_COPY_DEST, D3D12_RESOURCE_STATE_PRESENT);
        transition(commands.Get(), motion.Get(), shaderRead, D3D12_RESOURCE_STATE_UNORDERED_ACCESS);
        transition(commands.Get(), depth.Get(), shaderRead, D3D12_RESOURCE_STATE_UNORDERED_ACCESS);
        auto prior = haveHistory ? previousCamera : camera;
        float scaleX = camera.width / prior.width, scaleY = camera.height / prior.height;
        float shiftX = (camera.x - prior.x) / prior.width;
        float shiftY = (prior.y - camera.y) / prior.height;
        bool reset = !haveHistory || std::abs(shiftX) > 0.45f || std::abs(shiftY) > 0.45f ||
            scaleX < 0.65f || scaleX > 1.55f || scaleY < 0.65f || scaleY > 1.55f;
        struct {
            float width, height, motionWidth, motionHeight, scaleX, scaleY, shiftX, shiftY;
            uint32_t reset;
        } parameters{float(width), float(height), float(motionWidth), float(motionHeight), scaleX, scaleY, shiftX, shiftY, reset ? 1u : 0u};
        ID3D12DescriptorHeap* heaps[] = {descriptors.Get()};
        commands->SetDescriptorHeaps(1, heaps);
        commands->SetPipelineState(motionPipeline.Get());
        commands->SetComputeRootSignature(rootSignature.Get());
        commands->SetComputeRootDescriptorTable(0, descriptors->GetGPUDescriptorHandleForHeapStart());
        commands->SetComputeRoot32BitConstants(1, 9, &parameters, 0);
        commands->Dispatch((motionWidth + 7) / 8, (motionHeight + 7) / 8, 1);
        transition(commands.Get(), motion.Get(), D3D12_RESOURCE_STATE_UNORDERED_ACCESS, shaderRead);
        transition(commands.Get(), depth.Get(), D3D12_RESOURCE_STATE_UNORDERED_ACCESS, shaderRead);
        transition(commands.Get(), current.Get(), shaderRead, D3D12_RESOURCE_STATE_COPY_SOURCE);
        transition(commands.Get(), previous.Get(), shaderRead, D3D12_RESOURCE_STATE_COPY_DEST);
        commands->CopyResource(previous.Get(), current.Get());
        transition(commands.Get(), previous.Get(), D3D12_RESOURCE_STATE_COPY_DEST, shaderRead);
        transition(commands.Get(), current.Get(), D3D12_RESOURCE_STATE_COPY_SOURCE, shaderRead);
        check(commands->Close(), "Could not finish D3D12 frame commands");
        if (token) tagFrame(reset, scaleX, scaleY, shiftX, shiftY);
        ID3D12CommandList* lists[] = {commands.Get()};
        queue->ExecuteCommandLists(1, lists);
        check(queue->Signal(presentFence.Get(), ++gpuFrame), "Could not signal D3D12 rendering completion");

        mark(sl::PCLMarker::eRenderSubmitEnd);
        mark(sl::PCLMarker::ePresentStart);
        check(swapchain->Present(tearing ? 0 : 1, tearing ? DXGI_PRESENT_ALLOW_TEARING : 0), "D3D12 presentation failed");
        mark(sl::PCLMarker::ePresentEnd);
        if (token) {
            sl::DLSSGState state{};
            checkSl(streamline.generationState(streamline.viewport, state, nullptr), "Could not check DLSS Frame Generation status");
            require(state.status == sl::DLSSGStatus::eOk, "NVIDIA rejected this frame generation configuration");
        }

        previousCamera = camera;
        haveHistory = true;
        token = nullptr;
        if (!shown) {
            SetWindowPos(surface, HWND_TOP, 0, 0, width, height, SWP_NOACTIVATE | SWP_SHOWWINDOW);
            shown = true;
        }
        return true;
    }

    void tagFrame(bool reset, float sx, float sy, float dx, float dy) {
        sl::Constants constants{};
        constants.cameraViewToClip = affine(2 / camera.width, 2 / camera.height, 0.5f, 0, 0, -0.5f);
        constants.clipToCameraView = affine(camera.width * 0.5f, camera.height * 0.5f, 2, 0, 0, 1);
        constants.clipToLensClip = affine(1, 1, 1, 0, 0, 0);
        constants.clipToPrevClip = reset ? affine(1, 1, 1, 0, 0, 0) : affine(sx, sy, 1, 2 * dx, -2 * dy, 0);
        constants.prevClipToClip = reset ? affine(1, 1, 1, 0, 0, 0) : affine(1 / sx, 1 / sy, 1, -2 * dx / sx, 2 * dy / sy, 0);
        constants.jitterOffset = {0, 0};
        constants.mvecScale = {1, 1};
        constants.cameraPinholeOffset = {0, 0};
        constants.cameraPos = {camera.x, camera.y, -2};
        constants.cameraRight = {1, 0, 0};
        constants.cameraUp = {0, 1, 0};
        constants.cameraFwd = {0, 0, 1};
        constants.cameraNear = 1;
        constants.cameraFar = 3;
        constants.cameraFOV = 1;
        constants.cameraAspectRatio = camera.width / camera.height;
        constants.depthInverted = sl::Boolean::eFalse;
        constants.cameraMotionIncluded = sl::Boolean::eTrue;
        constants.motionVectors3D = sl::Boolean::eFalse;
        constants.orthographicProjection = sl::Boolean::eTrue;
        constants.reset = reset ? sl::Boolean::eTrue : sl::Boolean::eFalse;

        checkSl(streamline.setConstants(constants, *token, streamline.viewport), "Could not tag orthographic frame constants");
        sl::Resource worldResource(sl::ResourceType::eTex2d, current.Get(), shaderRead);
        sl::Resource motionResource(sl::ResourceType::eTex2d, motion.Get(), shaderRead);
        sl::Resource depthResource(sl::ResourceType::eTex2d, depth.Get(), shaderRead);
        sl::Extent imageArea{0, 0, width, height};
        sl::Extent motionArea{0, 0, motionWidth, motionHeight};
        constexpr auto useUntilPresent = sl::ResourceLifecycle::eValidUntilPresent;
        const sl::ResourceTag resources[] = {
            {&worldResource, sl::kBufferTypeHUDLessColor, useUntilPresent, &imageArea},
            {&motionResource, sl::kBufferTypeMotionVectors, useUntilPresent, &motionArea},
            {&depthResource, sl::kBufferTypeDepth, useUntilPresent, &motionArea}
        };
        checkSl(streamline.tag(*token, streamline.viewport, resources, _countof(resources), nullptr),
            "Could not tag DLSS Frame Generation textures");
    }

    void stop() noexcept {
        if (surface) ShowWindow(surface, SW_HIDE);
        if (generationOn) {
            try { streamline.setEnabled(false); }
            catch (...) {}
        }
        generationOn = false;
        if (swapchain && queue && presentFence) {
            if (SUCCEEDED(queue->Signal(presentFence.Get(), ++gpuFrame))) {
                try { waitForGpu(); }
                catch (...) {}
            }
        }
        frameStarted = captured = shown = haveHistory = false;
        token = nullptr;
        for (auto& backbuffer : backbuffers) backbuffer.Reset();
        swapchain.Reset();
        if (surface) DestroyWindow(surface);
        surface = nullptr;
        world.release(gl);
        finalColor.release(gl);
        descriptors.Reset();
        depth.Reset();
        motion.Reset();
        previous.Reset();
        current.Reset();
        width = height = 0;
    }
};

template<typename Function> int request(Presenter* session, Function call) {
    if (!session) return 0;
    try {
        lastError.clear();
        return call() ? 1 : 0;
    } catch (const std::exception& error) {
        lastError = error.what();
        session->stop();
        return -1;
    }
}
}

extern "C" {
__declspec(dllexport) Presenter* flare_dlss_open(const wchar_t* runtime) {
    try {
        lastError.clear();
        auto session = std::make_unique<Presenter>();
        if (!session->open(runtime)) return nullptr;
        return session.release();
    } catch (const std::exception& error) {
        lastError = error.what();
        return nullptr;
    }
}

__declspec(dllexport) int flare_dlss_begin(Presenter* session, UINT width, UINT height) {
    return request(session, [&] { return session->start(width, height); });
}

__declspec(dllexport) int flare_dlss_simulation_end(Presenter* session) {
    return request(session, [&] {
        session->mark(sl::PCLMarker::eSimulationEnd);
        session->mark(sl::PCLMarker::eRenderSubmitStart);
        return true;
    });
}

__declspec(dllexport) int flare_dlss_world(Presenter* session, float x, float y, float width, float height) {
    return request(session, [&] {
        session->captureWorld({x, y, width, height});
        return true;
    });
}

__declspec(dllexport) int flare_dlss_present(Presenter* session) {
    return request(session, [&] { return session->submit(); });
}

__declspec(dllexport) void flare_dlss_stop(Presenter* session) { if (session) session->stop(); }
__declspec(dllexport) void flare_dlss_close(Presenter* session) { delete session; }
__declspec(dllexport) const char* flare_dlss_error() { return lastError.c_str(); }
}

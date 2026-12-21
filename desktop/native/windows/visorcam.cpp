// Visor's camera for Windows: the glasses' live picture as a camera other programs list.
//
// One library with two halves. Visor loads it and hands it the pictures as the glasses encoded them; it decodes them
// with the system's decoder and leaves the newest one in memory shared by name. A program that opens the camera
// loads the same library as a DirectShow capture filter, which reads that picture thirty times a second, fits it in
// the size the program asked for, and sends it on. With no picture, or an old one, the camera is black.
#define WIN32_LEAN_AND_MEAN
#include <initguid.h>
#include <windows.h>
#include <objbase.h>
#include <cguid.h>
#include <dshow.h>
#include <amvideo.h>
#include <vfwmsgs.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mftransform.h>
#include <mferror.h>
#include <stdint.h>
#include <string.h>

// {6C1D2E5F-8A47-4B0E-9D53-2F7A51C0B7E4}
DEFINE_GUID(CLSID_VisorCamera, 0x6c1d2e5f, 0x8a47, 0x4b0e, 0x9d, 0x53, 0x2f, 0x7a, 0x51, 0xc0, 0xb7, 0xe4);
DEFINE_GUID(SUB_NV12, 0x3231564e, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);
DEFINE_GUID(SUB_YUY2, 0x32595559, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);
DEFINE_GUID(SUB_HEVC, 0x43564548, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);
DEFINE_GUID(SUB_H264, 0x34363248, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);
DEFINE_GUID(PINS_SET, 0x9b00f101, 0x1567, 0x11d1, 0xb3, 0xf1, 0x00, 0xaa, 0x00, 0x37, 0x61, 0xc5);
DEFINE_GUID(PIN_CAPTURE, 0xfb6c4281, 0x0353, 0x11d1, 0x90, 0x5f, 0x00, 0x00, 0xc0, 0xcc, 0x16, 0xba);
DEFINE_GUID(LOW_LATENCY, 0x9c27891a, 0xed7a, 0x40e1, 0x88, 0xe8, 0xb2, 0x27, 0x27, 0xa0, 0x24, 0xee);

#define CLSID_TEXT L"{6C1D2E5F-8A47-4B0E-9D53-2F7A51C0B7E4}"
#define CAMERAS_TEXT L"{860BB310-5D01-11d0-BD3B-00A0C911CE86}"
#define PROP_SET_UNSUPPORTED ((HRESULT)0x80070492L)
#define PROP_ID_UNSUPPORTED ((HRESULT)0x80070490L)

static HMODULE g_module;
static volatile LONG g_objects;

// ---- The picture both halves share -------------------------------------------------------------------------------

// The largest picture kept. A larger one is halved until it fits.
#define AREA (1920 * 1088)
#define OLD_MS 2000

struct Frames {
    DWORD magic;
    volatile LONG seq;        // odd while a picture is being written
    LONG width, height;       // of the picture in data: NV12, rows of width
    ULONGLONG at;             // when it was written, GetTickCount64
    volatile LONGLONG readAt; // when a program last took a picture
    BYTE data[AREA * 3 / 2];
};

static Frames* frames() {
    static Frames* shared;
    if (shared) return shared;
    HANDLE map = CreateFileMappingW(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, sizeof(Frames), L"Local\\VisorCamera.1");
    if (!map) return NULL;
    Frames* view = (Frames*)MapViewOfFile(map, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(Frames));
    if (!view) {
        CloseHandle(map);
        return NULL;
    }
    // Kept for the life of the process: both the handle and the view.
    if (InterlockedCompareExchangePointer((PVOID*)&shared, view, NULL) != NULL) {
        UnmapViewOfFile(view);
        CloseHandle(map);
    }
    return shared;
}

// ---- The filter's half --------------------------------------------------------------------------------------------

struct Format {
    LONG w, h;
    bool yuy2;
};

// The first is what a program gets when it does not choose.
static const Format FORMATS[] = {
    {1280, 720, false}, {1280, 720, true}, {1920, 1080, false}, {1920, 1080, true}, {720, 1280, false}, {720, 1280, true},
    {1080, 1920, false}, {1080, 1920, true}, {960, 720, false}, {960, 720, true}, {720, 960, false}, {720, 960, true},
};
#define FORMAT_COUNT ((int)(sizeof(FORMATS) / sizeof(FORMATS[0])))
static const REFERENCE_TIME FRAME = 333333;

static DWORD bytesOf(const Format& f) { return f.yuy2 ? (DWORD)(f.w * f.h * 2) : (DWORD)(f.w * f.h * 3 / 2); }

static void freeType(AM_MEDIA_TYPE* mt) {
    if (mt->pbFormat) CoTaskMemFree(mt->pbFormat);
    if (mt->pUnk) mt->pUnk->Release();
    ZeroMemory(mt, sizeof(*mt));
}

static HRESULT makeType(const Format& f, AM_MEDIA_TYPE* mt) {
    ZeroMemory(mt, sizeof(*mt));
    VIDEOINFOHEADER* v = (VIDEOINFOHEADER*)CoTaskMemAlloc(sizeof(VIDEOINFOHEADER));
    if (!v) return E_OUTOFMEMORY;
    ZeroMemory(v, sizeof(*v));
    v->AvgTimePerFrame = FRAME;
    v->dwBitRate = bytesOf(f) * 8 * 30;
    v->bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    v->bmiHeader.biWidth = f.w;
    v->bmiHeader.biHeight = f.h;
    v->bmiHeader.biPlanes = 1;
    v->bmiHeader.biBitCount = f.yuy2 ? 16 : 12;
    v->bmiHeader.biCompression = f.yuy2 ? MAKEFOURCC('Y', 'U', 'Y', '2') : MAKEFOURCC('N', 'V', '1', '2');
    v->bmiHeader.biSizeImage = bytesOf(f);
    mt->majortype = MEDIATYPE_Video;
    mt->subtype = f.yuy2 ? SUB_YUY2 : SUB_NV12;
    mt->bFixedSizeSamples = TRUE;
    mt->bTemporalCompression = FALSE;
    mt->lSampleSize = bytesOf(f);
    mt->formattype = FORMAT_VideoInfo;
    mt->cbFormat = sizeof(VIDEOINFOHEADER);
    mt->pbFormat = (BYTE*)v;
    return S_OK;
}

static HRESULT copyType(AM_MEDIA_TYPE* to, const AM_MEDIA_TYPE* from) {
    *to = *from;
    to->pbFormat = NULL;
    if (from->cbFormat && from->pbFormat) {
        to->pbFormat = (BYTE*)CoTaskMemAlloc(from->cbFormat);
        if (!to->pbFormat) return E_OUTOFMEMORY;
        memcpy(to->pbFormat, from->pbFormat, from->cbFormat);
    }
    if (to->pUnk) to->pUnk->AddRef();
    return S_OK;
}

// Which of the formats a whole type is, or -1.
static int formatOf(const AM_MEDIA_TYPE* mt) {
    if (!mt || !IsEqualGUID(mt->majortype, MEDIATYPE_Video) || !IsEqualGUID(mt->formattype, FORMAT_VideoInfo)) return -1;
    if (mt->cbFormat < sizeof(VIDEOINFOHEADER) || !mt->pbFormat) return -1;
    const BITMAPINFOHEADER& b = ((const VIDEOINFOHEADER*)mt->pbFormat)->bmiHeader;
    LONG h = b.biHeight < 0 ? -b.biHeight : b.biHeight;
    for (int i = 0; i < FORMAT_COUNT; i++) {
        const Format& f = FORMATS[i];
        if (f.w == b.biWidth && f.h == h && IsEqualGUID(mt->subtype, f.yuy2 ? SUB_YUY2 : SUB_NV12)) return i;
    }
    return -1;
}

struct Lock {
    CRITICAL_SECTION* cs;
    explicit Lock(CRITICAL_SECTION* c) : cs(c) { EnterCriticalSection(cs); }
    ~Lock() { LeaveCriticalSection(cs); }
};

// The newest picture, taken whole, and fitted in what a program asked for.
struct Shot {
    BYTE* picture;
    BYTE* plane;
    LONG width, height;

    Shot() : picture((BYTE*)HeapAlloc(GetProcessHeap(), 0, AREA * 3 / 2)), plane((BYTE*)HeapAlloc(GetProcessHeap(), 0, AREA * 3 / 2)), width(0), height(0) {}
    ~Shot() {
        if (picture) HeapFree(GetProcessHeap(), 0, picture);
        if (plane) HeapFree(GetProcessHeap(), 0, plane);
    }

    bool take() {
        Frames* f = frames();
        width = height = 0;
        if (!f || !picture) return false;
        f->readAt = (LONGLONG)GetTickCount64();
        for (int tries = 0; tries < 4; tries++) {
            LONG before = f->seq;
            if (before & 1) {
                Sleep(1);
                continue;
            }
            LONG w = f->width, h = f->height;
            ULONGLONG at = f->at;
            if (w <= 0 || h <= 0 || (w & 1) || (h & 1) || (LONGLONG)w * h > AREA) return false;
            if (GetTickCount64() - at > OLD_MS) return false;
            memcpy(picture, f->data, (size_t)w * h * 3 / 2);
            if (f->seq == before) {
                width = w;
                height = h;
                return true;
            }
        }
        return false;
    }

    // NV12 of w by h in out: the picture whole in the middle, black around it.
    void fit(BYTE* out, LONG w, LONG h) {
        memset(out, 16, (size_t)w * h);
        memset(out + (size_t)w * h, 128, (size_t)w * h / 2);
        if (!width) return;
        LONG dw = w, dh = (LONG)((LONGLONG)height * w / width);
        if (dh > h) {
            dh = h;
            dw = (LONG)((LONGLONG)width * h / height);
        }
        dw &= ~1;
        dh &= ~1;
        if (dw < 2 || dh < 2) return;
        LONG ox = ((w - dw) / 2) & ~1, oy = ((h - dh) / 2) & ~1;
        const BYTE* sy = picture;
        const BYTE* suv = picture + (size_t)width * height;
        // 16.16 steps; the luma is weighed between neighbours, the colour is taken as it is.
        LONGLONG stepX = ((LONGLONG)width << 16) / dw, stepY = ((LONGLONG)height << 16) / dh;
        for (LONG y = 0; y < dh; y++) {
            LONGLONG fy = y * stepY;
            LONG y0 = (LONG)(fy >> 16), y1 = y0 + 1 < height ? y0 + 1 : y0, wy = (LONG)((fy >> 8) & 255);
            const BYTE* a = sy + (size_t)y0 * width;
            const BYTE* b = sy + (size_t)y1 * width;
            BYTE* d = out + (size_t)(oy + y) * w + ox;
            for (LONG x = 0; x < dw; x++) {
                LONGLONG fx = x * stepX;
                LONG x0 = (LONG)(fx >> 16), x1 = x0 + 1 < width ? x0 + 1 : x0, wx = (LONG)((fx >> 8) & 255);
                LONG top = a[x0] * (256 - wx) + a[x1] * wx, bottom = b[x0] * (256 - wx) + b[x1] * wx;
                d[x] = (BYTE)((top * (256 - wy) + bottom * wy) >> 16);
            }
        }
        BYTE* duv = out + (size_t)w * h;
        for (LONG y = 0; y < dh / 2; y++) {
            LONG row = (LONG)((y * stepY) >> 16);
            if (row >= height / 2) row = height / 2 - 1;
            const BYTE* s = suv + (size_t)row * width;
            BYTE* d = duv + (size_t)(oy / 2 + y) * w + ox;
            for (LONG x = 0; x < dw / 2; x++) {
                LONG col = (LONG)((x * stepX) >> 16);
                if (col >= width / 2) col = width / 2 - 1;
                d[2 * x] = s[2 * col];
                d[2 * x + 1] = s[2 * col + 1];
            }
        }
    }

    void fill(BYTE* out, const Format& f) {
        take();
        if (!f.yuy2) {
            fit(out, f.w, f.h);
            return;
        }
        if (!plane) return;
        fit(plane, f.w, f.h);
        const BYTE* uv = plane + (size_t)f.w * f.h;
        for (LONG y = 0; y < f.h; y++) {
            const BYTE* ly = plane + (size_t)y * f.w;
            const BYTE* lc = uv + (size_t)(y / 2) * f.w;
            BYTE* d = out + (size_t)y * f.w * 2;
            for (LONG x = 0; x < f.w; x += 2) {
                d[0] = ly[x];
                d[1] = lc[x];
                d[2] = ly[x + 1];
                d[3] = lc[x + 1];
                d += 4;
            }
        }
    }
};

struct Camera;

struct Out : IPin, IAMStreamConfig, IKsPropertySet {
    Camera* cam;

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID id, void** out);
    STDMETHODIMP_(ULONG) AddRef();
    STDMETHODIMP_(ULONG) Release();
    // IPin
    STDMETHODIMP Connect(IPin* to, const AM_MEDIA_TYPE* asked);
    STDMETHODIMP ReceiveConnection(IPin*, const AM_MEDIA_TYPE*) { return E_UNEXPECTED; }
    STDMETHODIMP Disconnect();
    STDMETHODIMP ConnectedTo(IPin** pin);
    STDMETHODIMP ConnectionMediaType(AM_MEDIA_TYPE* mt);
    STDMETHODIMP QueryPinInfo(PIN_INFO* info);
    STDMETHODIMP QueryDirection(PIN_DIRECTION* dir) {
        if (!dir) return E_POINTER;
        *dir = PINDIR_OUTPUT;
        return S_OK;
    }
    STDMETHODIMP QueryId(LPWSTR* id);
    STDMETHODIMP QueryAccept(const AM_MEDIA_TYPE* mt) { return formatOf(mt) >= 0 ? S_OK : S_FALSE; }
    STDMETHODIMP EnumMediaTypes(IEnumMediaTypes** out);
    STDMETHODIMP QueryInternalConnections(IPin**, ULONG*) { return E_NOTIMPL; }
    STDMETHODIMP EndOfStream() { return E_UNEXPECTED; }
    STDMETHODIMP BeginFlush() { return E_UNEXPECTED; }
    STDMETHODIMP EndFlush() { return E_UNEXPECTED; }
    STDMETHODIMP NewSegment(REFERENCE_TIME, REFERENCE_TIME, double) { return S_OK; }
    // IAMStreamConfig
    STDMETHODIMP SetFormat(AM_MEDIA_TYPE* mt);
    STDMETHODIMP GetFormat(AM_MEDIA_TYPE** mt);
    STDMETHODIMP GetNumberOfCapabilities(int* count, int* size);
    STDMETHODIMP GetStreamCaps(int index, AM_MEDIA_TYPE** mt, BYTE* caps);
    // IKsPropertySet
    STDMETHODIMP Set(REFGUID, DWORD, LPVOID, DWORD, LPVOID, DWORD) { return E_NOTIMPL; }
    STDMETHODIMP Get(REFGUID set, DWORD id, LPVOID, DWORD, LPVOID data, DWORD size, DWORD* returned);
    STDMETHODIMP QuerySupported(REFGUID set, DWORD id, DWORD* support);
};

struct Camera : IBaseFilter {
    volatile LONG refs;
    CRITICAL_SECTION lock;
    FILTER_STATE state;
    IReferenceClock* clock;
    IFilterGraph* graph; // not counted: the graph owns the filter
    WCHAR name[128];
    Out out;

    IPin* peer;
    IMemInputPin* input;
    IMemAllocator* alloc;
    AM_MEDIA_TYPE type;
    int format; // of the connection
    int wanted; // asked for with SetFormat, or -1

    HANDLE thread;
    HANDLE quit;
    volatile LONG delivering;
    REFERENCE_TIME start;

    Camera() : refs(1), state(State_Stopped), clock(NULL), graph(NULL), peer(NULL), input(NULL), alloc(NULL), format(0), wanted(-1), thread(NULL), delivering(0), start(0) {
        InitializeCriticalSection(&lock);
        name[0] = 0;
        ZeroMemory(&type, sizeof(type));
        out.cam = this;
        quit = CreateEventW(NULL, TRUE, FALSE, NULL);
        InterlockedIncrement(&g_objects);
    }
    virtual ~Camera() {
        halt();
        drop();
        if (clock) clock->Release();
        CloseHandle(quit);
        DeleteCriticalSection(&lock);
        InterlockedDecrement(&g_objects);
    }

    void drop() {
        if (alloc) alloc->Release();
        if (input) input->Release();
        if (peer) peer->Release();
        alloc = NULL;
        input = NULL;
        peer = NULL;
        freeType(&type);
    }

    void begin() {
        if (thread || !peer || !alloc) return;
        ResetEvent(quit);
        thread = CreateThread(NULL, 0, loop, this, 0, NULL);
    }

    // The thread takes no lock, so it can be waited for under one.
    void halt() {
        delivering = 0;
        if (alloc) alloc->Decommit();
        if (!thread) return;
        SetEvent(quit);
        WaitForSingleObject(thread, INFINITE);
        CloseHandle(thread);
        thread = NULL;
    }

    static DWORD WINAPI loop(void* self) {
        Camera* c = (Camera*)self;
        CoInitializeEx(NULL, COINIT_MULTITHREADED);
        const Format f = FORMATS[c->format];
        IReferenceClock* clock = c->clock;
        if (clock) clock->AddRef();
        {
            Shot shot;
            LARGE_INTEGER rate, began, now;
            QueryPerformanceFrequency(&rate);
            QueryPerformanceCounter(&began);
            LONGLONG n = 0, sent = 0;
            for (;;) {
                QueryPerformanceCounter(&now);
                LONGLONG ms = (now.QuadPart - began.QuadPart) * 1000 / rate.QuadPart;
                LONGLONG due = n * 1000 / 30;
                // Far behind, after a stall: go on from now and do not run to catch up.
                if (ms - due > 500) {
                    n = ms * 30 / 1000;
                    due = n * 1000 / 30;
                }
                if (WaitForSingleObject(c->quit, due > ms ? (DWORD)(due - ms) : 0) == WAIT_OBJECT_0) break;
                n++;
                if (!c->delivering) continue;
                IMediaSample* sample = NULL;
                if (FAILED(c->alloc->GetBuffer(&sample, NULL, NULL, 0)) || !sample) continue;
                BYTE* data = NULL;
                if (SUCCEEDED(sample->GetPointer(&data)) && data && sample->GetSize() >= (LONG)bytesOf(f)) {
                    shot.fill(data, f);
                    sample->SetActualDataLength((LONG)bytesOf(f));
                    REFERENCE_TIME from = sent * FRAME, to;
                    if (clock && SUCCEEDED(clock->GetTime(&from))) {
                        from -= c->start;
                        if (from < 0) from = 0;
                    }
                    to = from + FRAME;
                    sample->SetTime(&from, &to);
                    sample->SetSyncPoint(TRUE);
                    sample->SetDiscontinuity(sent == 0);
                    sample->SetPreroll(FALSE);
                    // Anything but a plain yes means the program wants no more for now.
                    if (c->input->Receive(sample) != S_OK) c->delivering = 0;
                    sent++;
                }
                sample->Release();
            }
        }
        if (clock) clock->Release();
        CoUninitialize();
        return 0;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID id, void** to) {
        if (!to) return E_POINTER;
        if (IsEqualGUID(id, IID_IUnknown) || IsEqualGUID(id, IID_IPersist) || IsEqualGUID(id, IID_IMediaFilter) || IsEqualGUID(id, IID_IBaseFilter)) {
            *to = static_cast<IBaseFilter*>(this);
            AddRef();
            return S_OK;
        }
        *to = NULL;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() { return (ULONG)InterlockedIncrement(&refs); }
    STDMETHODIMP_(ULONG) Release() {
        LONG left = InterlockedDecrement(&refs);
        if (left == 0) delete this;
        return (ULONG)left;
    }
    // IPersist
    STDMETHODIMP GetClassID(CLSID* id) {
        if (!id) return E_POINTER;
        *id = CLSID_VisorCamera;
        return S_OK;
    }
    // IMediaFilter
    STDMETHODIMP Stop() {
        Lock l(&lock);
        halt();
        state = State_Stopped;
        return S_OK;
    }
    STDMETHODIMP Pause() {
        Lock l(&lock);
        if (state == State_Stopped) {
            if (alloc) alloc->Commit();
            begin();
        }
        delivering = 0;
        state = State_Paused;
        return S_OK;
    }
    STDMETHODIMP Run(REFERENCE_TIME from) {
        Lock l(&lock);
        if (state == State_Stopped) {
            if (alloc) alloc->Commit();
            begin();
        }
        start = from;
        delivering = 1;
        state = State_Running;
        return S_OK;
    }
    STDMETHODIMP GetState(DWORD, FILTER_STATE* now) {
        if (!now) return E_POINTER;
        Lock l(&lock);
        *now = state;
        // A camera has nothing to show while paused.
        return state == State_Paused ? VFW_S_CANT_CUE : S_OK;
    }
    STDMETHODIMP SetSyncSource(IReferenceClock* to) {
        Lock l(&lock);
        if (to) to->AddRef();
        if (clock) clock->Release();
        clock = to;
        return S_OK;
    }
    STDMETHODIMP GetSyncSource(IReferenceClock** to) {
        if (!to) return E_POINTER;
        Lock l(&lock);
        *to = clock;
        if (clock) clock->AddRef();
        return S_OK;
    }
    // IBaseFilter
    STDMETHODIMP EnumPins(IEnumPins** to);
    STDMETHODIMP FindPin(LPCWSTR id, IPin** pin) {
        if (!pin) return E_POINTER;
        if (id && lstrcmpW(id, L"Capture") == 0) {
            *pin = &out;
            out.AddRef();
            return S_OK;
        }
        *pin = NULL;
        return VFW_E_NOT_FOUND;
    }
    STDMETHODIMP QueryFilterInfo(FILTER_INFO* info) {
        if (!info) return E_POINTER;
        Lock l(&lock);
        lstrcpynW(info->achName, name, 128);
        info->pGraph = graph;
        if (graph) graph->AddRef();
        return S_OK;
    }
    STDMETHODIMP JoinFilterGraph(IFilterGraph* to, LPCWSTR as) {
        Lock l(&lock);
        graph = to;
        if (as) lstrcpynW(name, as, 128);
        else name[0] = 0;
        return S_OK;
    }
    STDMETHODIMP QueryVendorInfo(LPWSTR*) { return E_NOTIMPL; }
};

struct Types : IEnumMediaTypes {
    volatile LONG refs;
    int first; // put before the others, or -1
    int at;

    Types(int f, int a) : refs(1), first(f), at(a) { InterlockedIncrement(&g_objects); }
    virtual ~Types() { InterlockedDecrement(&g_objects); }
    int index(int n) const {
        if (first < 0) return n;
        if (n == 0) return first;
        return n <= first ? n - 1 : n;
    }
    STDMETHODIMP QueryInterface(REFIID id, void** to) {
        if (!to) return E_POINTER;
        if (IsEqualGUID(id, IID_IUnknown) || IsEqualGUID(id, IID_IEnumMediaTypes)) {
            *to = this;
            AddRef();
            return S_OK;
        }
        *to = NULL;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() { return (ULONG)InterlockedIncrement(&refs); }
    STDMETHODIMP_(ULONG) Release() {
        LONG left = InterlockedDecrement(&refs);
        if (left == 0) delete this;
        return (ULONG)left;
    }
    STDMETHODIMP Next(ULONG wanted, AM_MEDIA_TYPE** types, ULONG* fetched) {
        if (!types) return E_POINTER;
        ULONG got = 0;
        while (got < wanted && at < FORMAT_COUNT) {
            AM_MEDIA_TYPE* mt = (AM_MEDIA_TYPE*)CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE));
            if (!mt) break;
            if (FAILED(makeType(FORMATS[index(at)], mt))) {
                CoTaskMemFree(mt);
                break;
            }
            types[got++] = mt;
            at++;
        }
        if (fetched) *fetched = got;
        return got == wanted ? S_OK : S_FALSE;
    }
    STDMETHODIMP Skip(ULONG n) {
        at += (int)n;
        if (at > FORMAT_COUNT) {
            at = FORMAT_COUNT;
            return S_FALSE;
        }
        return S_OK;
    }
    STDMETHODIMP Reset() {
        at = 0;
        return S_OK;
    }
    STDMETHODIMP Clone(IEnumMediaTypes** to) {
        if (!to) return E_POINTER;
        *to = new Types(first, at);
        return S_OK;
    }
};

struct Pins : IEnumPins {
    volatile LONG refs;
    Camera* cam;
    int at;

    Pins(Camera* c, int a) : refs(1), cam(c), at(a) {
        cam->AddRef();
        InterlockedIncrement(&g_objects);
    }
    virtual ~Pins() {
        cam->Release();
        InterlockedDecrement(&g_objects);
    }
    STDMETHODIMP QueryInterface(REFIID id, void** to) {
        if (!to) return E_POINTER;
        if (IsEqualGUID(id, IID_IUnknown) || IsEqualGUID(id, IID_IEnumPins)) {
            *to = this;
            AddRef();
            return S_OK;
        }
        *to = NULL;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() { return (ULONG)InterlockedIncrement(&refs); }
    STDMETHODIMP_(ULONG) Release() {
        LONG left = InterlockedDecrement(&refs);
        if (left == 0) delete this;
        return (ULONG)left;
    }
    STDMETHODIMP Next(ULONG wanted, IPin** pins, ULONG* fetched) {
        if (!pins) return E_POINTER;
        ULONG got = 0;
        if (wanted > 0 && at == 0) {
            pins[0] = &cam->out;
            cam->out.AddRef();
            at = 1;
            got = 1;
        }
        if (fetched) *fetched = got;
        return got == wanted ? S_OK : S_FALSE;
    }
    STDMETHODIMP Skip(ULONG n) {
        if (n == 0) return S_OK;
        bool had = at == 0 && n == 1;
        at = 1;
        return had ? S_OK : S_FALSE;
    }
    STDMETHODIMP Reset() {
        at = 0;
        return S_OK;
    }
    STDMETHODIMP Clone(IEnumPins** to) {
        if (!to) return E_POINTER;
        *to = new Pins(cam, at);
        return S_OK;
    }
};

STDMETHODIMP Camera::EnumPins(IEnumPins** to) {
    if (!to) return E_POINTER;
    *to = new Pins(this, 0);
    return S_OK;
}

STDMETHODIMP Out::QueryInterface(REFIID id, void** to) {
    if (!to) return E_POINTER;
    if (IsEqualGUID(id, IID_IUnknown) || IsEqualGUID(id, IID_IPin)) *to = static_cast<IPin*>(this);
    else if (IsEqualGUID(id, IID_IAMStreamConfig)) *to = static_cast<IAMStreamConfig*>(this);
    else if (IsEqualGUID(id, IID_IKsPropertySet)) *to = static_cast<IKsPropertySet*>(this);
    else {
        *to = NULL;
        return E_NOINTERFACE;
    }
    AddRef();
    return S_OK;
}
STDMETHODIMP_(ULONG) Out::AddRef() { return cam->AddRef(); }
STDMETHODIMP_(ULONG) Out::Release() { return cam->Release(); }

STDMETHODIMP Out::Connect(IPin* to, const AM_MEDIA_TYPE* asked) {
    if (!to) return E_POINTER;
    Lock l(&cam->lock);
    if (cam->peer) return VFW_E_ALREADY_CONNECTED;
    if (cam->state != State_Stopped) return VFW_E_NOT_STOPPED;
    int order[FORMAT_COUNT];
    int n = 0;
    bool whole = asked && !IsEqualGUID(asked->formattype, GUID_NULL) && asked->pbFormat;
    if (whole) {
        int i = formatOf(asked);
        if (i < 0) return VFW_E_TYPE_NOT_ACCEPTED;
        order[n++] = i;
    } else {
        if (asked && !IsEqualGUID(asked->majortype, GUID_NULL) && !IsEqualGUID(asked->majortype, MEDIATYPE_Video)) return VFW_E_TYPE_NOT_ACCEPTED;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < FORMAT_COUNT; i++) {
                if ((pass == 0) != (i == cam->wanted)) continue;
                if (asked && !IsEqualGUID(asked->subtype, GUID_NULL) && !IsEqualGUID(asked->subtype, FORMATS[i].yuy2 ? SUB_YUY2 : SUB_NV12)) continue;
                order[n++] = i;
            }
        }
    }
    for (int k = 0; k < n; k++) {
        const Format& f = FORMATS[order[k]];
        AM_MEDIA_TYPE mt;
        if (FAILED(makeType(f, &mt))) return E_OUTOFMEMORY;
        if (FAILED(to->ReceiveConnection(this, &mt))) {
            freeType(&mt);
            continue;
        }
        // The program's pin takes it: agree on where the pictures are put.
        IMemInputPin* input = NULL;
        IMemAllocator* alloc = NULL;
        HRESULT hr = to->QueryInterface(IID_IMemInputPin, (void**)&input);
        if (SUCCEEDED(hr)) {
            if (FAILED(input->GetAllocator(&alloc)) || !alloc) {
                alloc = NULL;
                hr = CoCreateInstance(CLSID_MemoryAllocator, NULL, CLSCTX_INPROC_SERVER, IID_IMemAllocator, (void**)&alloc);
            }
        }
        if (SUCCEEDED(hr)) {
            ALLOCATOR_PROPERTIES want = {1, (long)bytesOf(f), 1, 0}, needs, got;
            if (SUCCEEDED(input->GetAllocatorRequirements(&needs))) {
                if (needs.cbAlign > 1) want.cbAlign = needs.cbAlign;
                if (needs.cBuffers > want.cBuffers) want.cBuffers = needs.cBuffers;
                if (needs.cbPrefix > 0) want.cbPrefix = needs.cbPrefix;
            }
            hr = alloc->SetProperties(&want, &got);
            if (SUCCEEDED(hr) && got.cbBuffer < (long)bytesOf(f)) hr = E_FAIL;
            if (SUCCEEDED(hr)) hr = input->NotifyAllocator(alloc, FALSE);
        }
        if (FAILED(hr)) {
            if (alloc) alloc->Release();
            if (input) input->Release();
            to->Disconnect();
            freeType(&mt);
            continue;
        }
        cam->peer = to;
        to->AddRef();
        cam->input = input;
        cam->alloc = alloc;
        cam->type = mt;
        cam->format = order[k];
        return S_OK;
    }
    return VFW_E_NO_ACCEPTABLE_TYPES;
}

STDMETHODIMP Out::Disconnect() {
    Lock l(&cam->lock);
    if (cam->state != State_Stopped) return VFW_E_NOT_STOPPED;
    if (!cam->peer) return S_FALSE;
    cam->halt();
    cam->drop();
    return S_OK;
}

STDMETHODIMP Out::ConnectedTo(IPin** pin) {
    if (!pin) return E_POINTER;
    Lock l(&cam->lock);
    *pin = cam->peer;
    if (!cam->peer) return VFW_E_NOT_CONNECTED;
    cam->peer->AddRef();
    return S_OK;
}

STDMETHODIMP Out::ConnectionMediaType(AM_MEDIA_TYPE* mt) {
    if (!mt) return E_POINTER;
    Lock l(&cam->lock);
    if (!cam->peer) {
        ZeroMemory(mt, sizeof(*mt));
        return VFW_E_NOT_CONNECTED;
    }
    return copyType(mt, &cam->type);
}

STDMETHODIMP Out::QueryPinInfo(PIN_INFO* info) {
    if (!info) return E_POINTER;
    info->pFilter = cam;
    cam->AddRef();
    info->dir = PINDIR_OUTPUT;
    lstrcpynW(info->achName, L"Capture", 128);
    return S_OK;
}

STDMETHODIMP Out::QueryId(LPWSTR* id) {
    if (!id) return E_POINTER;
    static const WCHAR NAME[] = L"Capture";
    *id = (LPWSTR)CoTaskMemAlloc(sizeof(NAME));
    if (!*id) return E_OUTOFMEMORY;
    memcpy(*id, NAME, sizeof(NAME));
    return S_OK;
}

STDMETHODIMP Out::EnumMediaTypes(IEnumMediaTypes** to) {
    if (!to) return E_POINTER;
    Lock l(&cam->lock);
    *to = new Types(cam->wanted, 0);
    return S_OK;
}

STDMETHODIMP Out::SetFormat(AM_MEDIA_TYPE* mt) {
    Lock l(&cam->lock);
    if (!mt) {
        cam->wanted = -1;
        return S_OK;
    }
    int i = formatOf(mt);
    if (i < 0) return VFW_E_INVALIDMEDIATYPE;
    if (cam->state != State_Stopped) return VFW_E_NOT_STOPPED;
    cam->wanted = i;
    // Already joined to a program in another size: the graph joins them again in this one.
    if (cam->peer && cam->format != i && cam->graph) cam->graph->Reconnect(this);
    return S_OK;
}

STDMETHODIMP Out::GetFormat(AM_MEDIA_TYPE** mt) {
    if (!mt) return E_POINTER;
    Lock l(&cam->lock);
    *mt = (AM_MEDIA_TYPE*)CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE));
    if (!*mt) return E_OUTOFMEMORY;
    int i = cam->peer ? cam->format : (cam->wanted >= 0 ? cam->wanted : 0);
    HRESULT hr = makeType(FORMATS[i], *mt);
    if (FAILED(hr)) {
        CoTaskMemFree(*mt);
        *mt = NULL;
    }
    return hr;
}

STDMETHODIMP Out::GetNumberOfCapabilities(int* count, int* size) {
    if (!count || !size) return E_POINTER;
    *count = FORMAT_COUNT;
    *size = sizeof(VIDEO_STREAM_CONFIG_CAPS);
    return S_OK;
}

STDMETHODIMP Out::GetStreamCaps(int index, AM_MEDIA_TYPE** mt, BYTE* caps) {
    if (!mt || !caps) return E_POINTER;
    if (index < 0) return E_INVALIDARG;
    if (index >= FORMAT_COUNT) return S_FALSE;
    const Format& f = FORMATS[index];
    *mt = (AM_MEDIA_TYPE*)CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE));
    if (!*mt) return E_OUTOFMEMORY;
    HRESULT hr = makeType(f, *mt);
    if (FAILED(hr)) {
        CoTaskMemFree(*mt);
        *mt = NULL;
        return hr;
    }
    VIDEO_STREAM_CONFIG_CAPS* c = (VIDEO_STREAM_CONFIG_CAPS*)caps;
    ZeroMemory(c, sizeof(*c));
    c->guid = FORMAT_VideoInfo;
    c->InputSize.cx = c->MinCroppingSize.cx = c->MaxCroppingSize.cx = c->MinOutputSize.cx = c->MaxOutputSize.cx = f.w;
    c->InputSize.cy = c->MinCroppingSize.cy = c->MaxCroppingSize.cy = c->MinOutputSize.cy = c->MaxOutputSize.cy = f.h;
    c->CropGranularityX = c->CropGranularityY = 1;
    c->CropAlignX = c->CropAlignY = 1;
    c->OutputGranularityX = c->OutputGranularityY = 1;
    c->MinFrameInterval = c->MaxFrameInterval = FRAME;
    c->MinBitsPerSecond = c->MaxBitsPerSecond = (LONG)(bytesOf(f) * 8 * 30);
    return S_OK;
}

STDMETHODIMP Out::Get(REFGUID set, DWORD id, LPVOID, DWORD, LPVOID data, DWORD size, DWORD* returned) {
    if (!IsEqualGUID(set, PINS_SET)) return PROP_SET_UNSUPPORTED;
    if (id != 0) return PROP_ID_UNSUPPORTED;
    if (!data && !returned) return E_POINTER;
    if (returned) *returned = sizeof(GUID);
    if (!data) return S_OK;
    if (size < sizeof(GUID)) return E_UNEXPECTED;
    *(GUID*)data = PIN_CAPTURE;
    return S_OK;
}

STDMETHODIMP Out::QuerySupported(REFGUID set, DWORD id, DWORD* support) {
    if (!IsEqualGUID(set, PINS_SET)) return PROP_SET_UNSUPPORTED;
    if (id != 0) return PROP_ID_UNSUPPORTED;
    if (support) *support = 1; // can be read
    return S_OK;
}

struct Factory : IClassFactory {
    STDMETHODIMP QueryInterface(REFIID id, void** to) {
        if (!to) return E_POINTER;
        if (IsEqualGUID(id, IID_IUnknown) || IsEqualGUID(id, IID_IClassFactory)) {
            *to = this;
            return S_OK;
        }
        *to = NULL;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() { return 2; }
    STDMETHODIMP_(ULONG) Release() { return 1; }
    STDMETHODIMP CreateInstance(IUnknown* outer, REFIID id, void** to) {
        if (!to) return E_POINTER;
        *to = NULL;
        if (outer) return CLASS_E_NOAGGREGATION;
        Camera* cam = new Camera();
        HRESULT hr = cam->QueryInterface(id, to);
        cam->Release();
        return hr;
    }
    STDMETHODIMP LockServer(BOOL on) {
        if (on) InterlockedIncrement(&g_objects);
        else InterlockedDecrement(&g_objects);
        return S_OK;
    }
};

static Factory g_factory;

STDAPI DllGetClassObject(REFCLSID cls, REFIID id, LPVOID* to) {
    if (!to) return E_POINTER;
    *to = NULL;
    if (!IsEqualGUID(cls, CLSID_VisorCamera)) return CLASS_E_CLASSNOTAVAILABLE;
    return g_factory.QueryInterface(id, to);
}

STDAPI DllCanUnloadNow() { return g_objects == 0 ? S_OK : S_FALSE; }

extern "C" BOOL WINAPI DllMain(HINSTANCE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        g_module = module;
        DisableThreadLibraryCalls(module);
    }
    return TRUE;
}

// ---- Listing the camera, for this person only: no administrator is asked ------------------------------------------

#define CLASS_KEY L"Software\\Classes\\CLSID\\" CLSID_TEXT
#define LISTED_KEY L"Software\\Classes\\CLSID\\" CAMERAS_TEXT L"\\Instance\\" CLSID_TEXT

static LONG put(HKEY key, const WCHAR* name, const WCHAR* text) {
    return RegSetValueExW(key, name, 0, REG_SZ, (const BYTE*)text, (DWORD)((lstrlenW(text) + 1) * sizeof(WCHAR)));
}

// 0, or what could not be done: -1 this file's own path, -2 a key, -3 a value.
extern "C" int visorcam_register(const WCHAR* name) {
    WCHAR path[MAX_PATH];
    DWORD length = GetModuleFileNameW(g_module, path, MAX_PATH);
    if (length == 0 || length >= MAX_PATH) return -1;
    HKEY key;
    LONG bad = 0;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, CLASS_KEY, 0, NULL, 0, KEY_WRITE, NULL, &key, NULL) != ERROR_SUCCESS) return -2;
    bad |= put(key, NULL, name);
    RegCloseKey(key);
    if (RegCreateKeyExW(HKEY_CURRENT_USER, CLASS_KEY L"\\InprocServer32", 0, NULL, 0, KEY_WRITE, NULL, &key, NULL) != ERROR_SUCCESS) return -2;
    bad |= put(key, NULL, path);
    bad |= put(key, L"ThreadingModel", L"Both");
    RegCloseKey(key);
    if (RegCreateKeyExW(HKEY_CURRENT_USER, LISTED_KEY, 0, NULL, 0, KEY_WRITE, NULL, &key, NULL) != ERROR_SUCCESS) return -2;
    bad |= put(key, L"FriendlyName", name);
    bad |= put(key, L"CLSID", CLSID_TEXT);
    // A filter of no merit with no pins told of: it is found as a camera, never picked to complete a graph.
    static const BYTE DATA[] = {0x02, 0, 0, 0, 0, 0, 0x20, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    bad |= RegSetValueExW(key, L"FilterData", 0, REG_BINARY, DATA, sizeof(DATA));
    RegCloseKey(key);
    return bad ? -3 : 0;
}

extern "C" int visorcam_unregister() {
    RegDeleteTreeW(HKEY_CURRENT_USER, LISTED_KEY);
    RegDeleteTreeW(HKEY_CURRENT_USER, CLASS_KEY);
    return 0;
}

// How the camera is listed: 1 as this very file, 2 as another copy of the library that is there, 0 not at all. A
// listing whose file is gone is none: no program can open it.
extern "C" int visorcam_registered() {
    WCHAR path[MAX_PATH], listed[MAX_PATH];
    DWORD length = GetModuleFileNameW(g_module, path, MAX_PATH);
    if (length == 0 || length >= MAX_PATH) return 0;
    DWORD size = sizeof(listed);
    if (RegGetValueW(HKEY_CURRENT_USER, CLASS_KEY L"\\InprocServer32", NULL, RRF_RT_REG_SZ, NULL, listed, &size) != ERROR_SUCCESS) return 0;
    bool own = lstrcmpiW(path, listed) == 0;
    if (!own && GetFileAttributesW(listed) == INVALID_FILE_ATTRIBUTES) return 0;
    size = sizeof(listed);
    if (RegGetValueW(HKEY_CURRENT_USER, LISTED_KEY, L"CLSID", RRF_RT_REG_SZ, NULL, listed, &size) != ERROR_SUCCESS) return 0;
    return own ? 1 : 2;
}

// 1 while a program is taking pictures from the camera.
extern "C" int visorcam_watched() {
    Frames* f = frames();
    if (!f || f->readAt == 0) return 0;
    return (LONGLONG)GetTickCount64() - f->readAt < OLD_MS ? 1 : 0;
}

// ---- Visor's half: the pictures decoded and left for the camera ----------------------------------------------------

// The system's media library is asked for by name, so a program that only opens the camera does not need it.
static struct {
    HRESULT(WINAPI* Startup)(ULONG, DWORD);
    HRESULT(WINAPI* Shutdown)();
    HRESULT(WINAPI* EnumEx)(GUID, UINT32, const MFT_REGISTER_TYPE_INFO*, const MFT_REGISTER_TYPE_INFO*, IMFActivate***, UINT32*);
    HRESULT(WINAPI* CreateSample)(IMFSample**);
    HRESULT(WINAPI* CreateBuffer)(DWORD, IMFMediaBuffer**);
    HRESULT(WINAPI* CreateType)(IMFMediaType**);
    bool ready;
} mf;

static bool media() {
    if (mf.ready) return true;
    HMODULE lib = LoadLibraryW(L"mfplat.dll");
    if (!lib) return false;
    mf.Startup = (decltype(mf.Startup))(void*)GetProcAddress(lib, "MFStartup");
    mf.Shutdown = (decltype(mf.Shutdown))(void*)GetProcAddress(lib, "MFShutdown");
    mf.EnumEx = (decltype(mf.EnumEx))(void*)GetProcAddress(lib, "MFTEnumEx");
    mf.CreateSample = (decltype(mf.CreateSample))(void*)GetProcAddress(lib, "MFCreateSample");
    mf.CreateBuffer = (decltype(mf.CreateBuffer))(void*)GetProcAddress(lib, "MFCreateMemoryBuffer");
    mf.CreateType = (decltype(mf.CreateType))(void*)GetProcAddress(lib, "MFCreateMediaType");
    mf.ready = mf.Startup && mf.Shutdown && mf.EnumEx && mf.CreateSample && mf.CreateBuffer && mf.CreateType;
    return mf.ready;
}

static struct {
    IMFTransform* decoder;
    bool started;
    bool makes;         // the decoder brings its own pictures
    DWORD size;         // of a picture it is handed, when it does not
    LONG width, height; // of what is shown
    LONG rows;          // of what is decoded: the colour starts after these
    LONG stride;
} dec;

// Why the decoder last said no, for the log.
static volatile LONG g_why;
extern "C" int visorcam_why() { return (int)g_why; }

// Picks NV12 out of what the decoder offers and reads how its pictures are laid out.
static HRESULT layout() {
    for (DWORD i = 0;; i++) {
        IMFMediaType* type = NULL;
        HRESULT hr = dec.decoder->GetOutputAvailableType(0, i, &type);
        if (FAILED(hr)) {
            g_why = hr;
            return hr;
        }
        GUID sub;
        if (SUCCEEDED(type->GetGUID(MF_MT_SUBTYPE, &sub)) && IsEqualGUID(sub, SUB_NV12)) {
            hr = dec.decoder->SetOutputType(0, type, 0);
            if (SUCCEEDED(hr)) {
                UINT64 packed = 0;
                type->GetUINT64(MF_MT_FRAME_SIZE, &packed);
                LONG w = (LONG)(packed >> 32), h = (LONG)(packed & 0xffffffff);
                dec.rows = h;
                dec.width = w;
                dec.height = h;
                UINT32 stride = 0;
                dec.stride = SUCCEEDED(type->GetUINT32(MF_MT_DEFAULT_STRIDE, &stride)) && (INT32)stride > 0 ? (LONG)stride : w;
                MFVideoArea area;
                if (SUCCEEDED(type->GetBlob(MF_MT_MINIMUM_DISPLAY_APERTURE, (UINT8*)&area, sizeof(area), NULL)) && area.Area.cx > 0 && area.Area.cy > 0) {
                    dec.width = area.Area.cx;
                    dec.height = area.Area.cy;
                }
                MFT_OUTPUT_STREAM_INFO info;
                ZeroMemory(&info, sizeof(info));
                dec.decoder->GetOutputStreamInfo(0, &info);
                dec.makes = (info.dwFlags & (MFT_OUTPUT_STREAM_PROVIDES_SAMPLES | MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES)) != 0;
                dec.size = info.cbSize;
            }
            type->Release();
            return hr;
        }
        type->Release();
    }
}

// The decoded picture into the shared memory, halved while it is too large for it.
static void leave(const BYTE* data, DWORD length) {
    Frames* f = frames();
    LONG w = dec.width & ~1, h = dec.height & ~1, stride = dec.stride, rows = dec.rows;
    if (!f || w < 2 || h < 2 || stride < w || rows < h) return;
    if ((ULONGLONG)stride * rows + (ULONGLONG)stride * (h / 2) > length) return;
    int step = 1;
    while ((LONGLONG)(w / step) * (h / step) > AREA) step *= 2;
    LONG ow = (w / step) & ~1, oh = (h / step) & ~1;
    const BYTE* colour = data + (size_t)stride * rows;
    InterlockedIncrement(&f->seq);
    f->magic = 0x4d414356;
    f->width = ow;
    f->height = oh;
    BYTE* y = f->data;
    BYTE* uv = f->data + (size_t)ow * oh;
    if (step == 1) {
        for (LONG r = 0; r < oh; r++) memcpy(y + (size_t)r * ow, data + (size_t)r * stride, ow);
        for (LONG r = 0; r < oh / 2; r++) memcpy(uv + (size_t)r * ow, colour + (size_t)r * stride, ow);
    } else {
        for (LONG r = 0; r < oh; r++) {
            const BYTE* s = data + (size_t)r * step * stride;
            for (LONG c = 0; c < ow; c++) y[(size_t)r * ow + c] = s[c * step];
        }
        for (LONG r = 0; r < oh / 2; r++) {
            const BYTE* s = colour + (size_t)r * step * stride;
            for (LONG c = 0; c < ow / 2; c++) {
                uv[(size_t)r * ow + 2 * c] = s[2 * c * step];
                uv[(size_t)r * ow + 2 * c + 1] = s[2 * c * step + 1];
            }
        }
    }
    f->at = GetTickCount64();
    InterlockedIncrement(&f->seq);
}

// Takes what the decoder has ready. Returns how many pictures, or -1.
static int drain() {
    int pictures = 0;
    for (;;) {
        MFT_OUTPUT_DATA_BUFFER out;
        ZeroMemory(&out, sizeof(out));
        if (!dec.makes) {
            IMFMediaBuffer* room = NULL;
            if (FAILED(mf.CreateSample(&out.pSample)) || FAILED(mf.CreateBuffer(dec.size ? dec.size : (DWORD)(AREA * 3), &room))) {
                if (out.pSample) out.pSample->Release();
                return -1;
            }
            out.pSample->AddBuffer(room);
            room->Release();
        }
        DWORD status = 0;
        HRESULT hr = dec.decoder->ProcessOutput(0, 1, &out, &status);
        if (out.pEvents) out.pEvents->Release();
        if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
            if (out.pSample) out.pSample->Release();
            if (FAILED(layout())) return -1;
            continue;
        }
        if (FAILED(hr)) {
            if (out.pSample) out.pSample->Release();
            if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) return pictures;
            g_why = hr;
            return -1;
        }
        if (out.pSample) {
            IMFMediaBuffer* whole = NULL;
            if (SUCCEEDED(out.pSample->ConvertToContiguousBuffer(&whole))) {
                BYTE* data = NULL;
                DWORD length = 0;
                if (SUCCEEDED(whole->Lock(&data, NULL, &length))) {
                    leave(data, length);
                    whole->Unlock();
                    pictures++;
                }
                whole->Release();
            }
            out.pSample->Release();
        }
    }
}

extern "C" void visorcam_close() {
    if (dec.decoder) {
        dec.decoder->Release();
        dec.decoder = NULL;
    }
    if (dec.started) {
        mf.Shutdown();
        dec.started = false;
    }
    // The camera goes black at once, not when the last picture grows old.
    Frames* f = frames();
    if (f) {
        InterlockedIncrement(&f->seq);
        f->width = f->height = 0;
        InterlockedIncrement(&f->seq);
    }
}

// Readies the decoder for H.264, or for HEVC. 0, or -2 when this computer has no decoder for it, -1 for anything else.
// Called, like visorcam_feed and visorcam_close, from one thread only.
extern "C" int visorcam_open(int hevc, int width, int height) {
    visorcam_close();
    if (!media() || !frames()) return -1;
    CoInitializeEx(NULL, COINIT_MULTITHREADED);
    if (FAILED(mf.Startup(MF_VERSION, MFSTARTUP_LITE))) return -1;
    dec.started = true;
    MFT_REGISTER_TYPE_INFO in = {MFMediaType_Video, hevc ? SUB_HEVC : SUB_H264};
    IMFActivate** found = NULL;
    UINT32 count = 0;
    HRESULT hr = mf.EnumEx(MFT_CATEGORY_VIDEO_DECODER, MFT_ENUM_FLAG_SYNCMFT | MFT_ENUM_FLAG_SORTANDFILTER, &in, NULL, &found, &count);
    if (FAILED(hr) || count == 0) {
        if (found) CoTaskMemFree(found);
        visorcam_close();
        return -2;
    }
    hr = found[0]->ActivateObject(IID_IMFTransform, (void**)&dec.decoder);
    for (UINT32 i = 0; i < count; i++) found[i]->Release();
    CoTaskMemFree(found);
    if (FAILED(hr) || !dec.decoder) {
        dec.decoder = NULL;
        visorcam_close();
        return -2;
    }
    IMFAttributes* how = NULL;
    if (SUCCEEDED(dec.decoder->GetAttributes(&how)) && how) {
        // A picture out for each one in: nothing is held back to reorder.
        how->SetUINT32(LOW_LATENCY, TRUE);
        how->Release();
    }
    IMFMediaType* type = NULL;
    hr = mf.CreateType(&type);
    if (SUCCEEDED(hr)) {
        type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
        type->SetGUID(MF_MT_SUBTYPE, hevc ? SUB_HEVC : SUB_H264);
        type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
        if (width > 0 && height > 0) type->SetUINT64(MF_MT_FRAME_SIZE, ((UINT64)(UINT32)width << 32) | (UINT32)height);
        hr = dec.decoder->SetInputType(0, type, 0);
        type->Release();
    }
    if (FAILED(hr)) {
        g_why = hr;
        visorcam_close();
        return -1;
    }
    // It may not know its pictures before the first one: then it says so when it does.
    layout();
    dec.decoder->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
    dec.decoder->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
    return 0;
}

// One picture as the glasses encoded it, with its start codes. Returns how many pictures came out, or -1.
extern "C" int visorcam_feed(const BYTE* unit, int length, LONGLONG micros) {
    if (!dec.decoder || !unit || length <= 0) return -1;
    IMFMediaBuffer* room = NULL;
    IMFSample* sample = NULL;
    if (FAILED(mf.CreateBuffer((DWORD)length, &room))) return -1;
    BYTE* to = NULL;
    if (SUCCEEDED(room->Lock(&to, NULL, NULL))) {
        memcpy(to, unit, (size_t)length);
        room->Unlock();
        room->SetCurrentLength((DWORD)length);
    }
    if (FAILED(mf.CreateSample(&sample))) {
        room->Release();
        return -1;
    }
    sample->AddBuffer(room);
    room->Release();
    sample->SetSampleTime(micros * 10);
    int pictures = 0;
    HRESULT hr = dec.decoder->ProcessInput(0, sample, 0);
    if (hr == MF_E_NOTACCEPTING) {
        int before = drain();
        if (before > 0) pictures += before;
        hr = dec.decoder->ProcessInput(0, sample, 0);
    }
    sample->Release();
    if (FAILED(hr)) {
        g_why = hr;
        return -1;
    }
    int after = drain();
    return after < 0 ? (pictures > 0 ? pictures : -1) : pictures + after;
}

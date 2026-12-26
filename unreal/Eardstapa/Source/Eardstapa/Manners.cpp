#include "Manners.h"

#include "Engine/Engine.h"
#include "Engine/GameViewportClient.h"
#include "Engine/World.h"
#include "Misc/App.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Panels.h"
#include "Widgets/SWindow.h"

#if PLATFORM_WINDOWS
#include "Windows/WindowsHWrapper.h"
#endif

DEFINE_LOG_CATEGORY_STATIC(LogHarisManners, Log, All);

AManners::AManners()
{
	PrimaryActorTick.bCanEverTick = true;
}

void AManners::BeginPlay()
{
	Super::BeginPlay();
	FParse::Value(FCommandLine::Get(), TEXT("MaxFps="), Front);
	FParse::Value(FCommandLine::Get(), TEXT("BackFps="), Back);
	Front = Front > 0 ? FMath::Max(Front, 10) : 0; // 0 for no cap
	Back = Back > 0 ? FMath::Max(Back, 10) : Front;
	bMinimise = FParse::Param(FCommandLine::Get(), TEXT("Minimised"));
	bNoView = FParse::Param(FCommandLine::Get(), TEXT("NoView"));
	if (!FParse::Param(FCommandLine::Get(), TEXT("NormalPriority")))
	{
		GiveWay();
	}
	Now = -1;
}

void AManners::GiveWay() const
{
#if PLATFORM_WINDOWS
	const bool bProcessor = ::SetPriorityClass(::GetCurrentProcess(), BELOW_NORMAL_PRIORITY_CLASS) != 0;
	// The same for the graphics card: D3DKMTSetProcessSchedulingPriorityClass of d3dkmthk.h, where 1 is below normal
	using FSet = LONG(WINAPI*)(HANDLE, int);
	const HMODULE Library = ::GetModuleHandleW(L"gdi32.dll");
	const FSet Set = Library ? reinterpret_cast<FSet>(reinterpret_cast<void*>(::GetProcAddress(Library, "D3DKMTSetProcessSchedulingPriorityClass"))) : nullptr;
	const LONG Said = Set ? Set(::GetCurrentProcess(), 1) : -1;
	UE_LOG(LogHarisManners, Display, TEXT("Gives way to other programs: processor %s, graphics card %s"), bProcessor ? TEXT("yes") : TEXT("no"), Said == 0 ? TEXT("yes") : *FString::Printf(TEXT("no (%08x)"), static_cast<uint32>(Said)));
#endif
}

bool AManners::IsSeen()
{
	const TSharedPtr<SWindow> Window = GetWorld()->GetGameViewport()->GetWindow();
	if (!Window)
	{
		return true;
	}
	if (Window->IsWindowMinimized())
	{
		return false;
	}
#if PLATFORM_WINDOWS
	const TSharedPtr<FGenericWindow> Native = Window->GetNativeWindow();
	const HWND Ours = Native ? static_cast<HWND>(Native->GetOSWindowHandle()) : nullptr;
	if (!Ours || !::IsWindow(Ours) || !::IsWindowVisible(Ours))
	{
		return true; // it has none on the screen, as with -RenderOffscreen: whoever started it so wants it drawn
	}
	using FAsk = HRESULT(WINAPI*)(HWND, DWORD, void*, DWORD);
	static const HMODULE Library = ::LoadLibraryW(L"dwmapi.dll");
	static const FAsk Ask = Library ? reinterpret_cast<FAsk>(reinterpret_cast<void*>(::GetProcAddress(Library, "DwmGetWindowAttribute"))) : nullptr;
	const auto Place = [](HWND Of, RECT& At) { return (Ask && Ask(Of, 9, &At, sizeof(At)) == S_OK) || ::GetWindowRect(Of, &At); }; // 9: without the shadow
	RECT At;
	if (!Ask || !Place(Ours, At))
	{
		return true;
	}
	// What is left of it when all that lies above it is taken away
	const HRGN Left = ::CreateRectRgnIndirect(&At), Desk = ::CreateRectRgn(::GetSystemMetrics(SM_XVIRTUALSCREEN), ::GetSystemMetrics(SM_YVIRTUALSCREEN),
		::GetSystemMetrics(SM_XVIRTUALSCREEN) + ::GetSystemMetrics(SM_CXVIRTUALSCREEN), ::GetSystemMetrics(SM_YVIRTUALSCREEN) + ::GetSystemMetrics(SM_CYVIRTUALSCREEN));
	int Remains = ::CombineRgn(Left, Left, Desk, RGN_AND);
	for (HWND Above = ::GetWindow(Ours, GW_HWNDPREV); Above && Remains != NULLREGION; Above = ::GetWindow(Above, GW_HWNDPREV))
	{
		DWORD Cloaked = 0; // 14: on another desktop, or an app that sleeps
		RECT Its;
		if (!::IsWindowVisible(Above) || ::IsIconic(Above) || (Ask(Above, 14, &Cloaked, sizeof(Cloaked)) == S_OK && Cloaked) || (::GetWindowLongPtrW(Above, GWL_EXSTYLE) & (WS_EX_LAYERED | WS_EX_TRANSPARENT)) || !Place(Above, Its))
		{
			continue; // one can see through a layered one
		}
		const HRGN Cover = ::CreateRectRgnIndirect(&Its);
		Remains = ::CombineRgn(Left, Left, Cover, RGN_DIFF);
		::DeleteObject(Cover);
	}
	::DeleteObject(Left);
	::DeleteObject(Desk);
	return Remains != NULLREGION;
#else
	return true;
#endif
}

bool AManners::IsWorldShown(const UWorld* World)
{
	const UGameViewportClient* Client = World->GetGameViewport();
	return Client && !Client->bDisableWorldRendering;
}

void AManners::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	if (UGameViewportClient* Client = GetWorld()->GetGameViewport())
	{
		const TSharedPtr<SWindow> Window = Client->GetWindow();
		if (bMinimise && Window && Window->IsVisible())
		{
			bMinimise = false;
			Window->Minimize();
		}
		if (FPlatformTime::Seconds() >= LookAgain)
		{
			LookAgain = FPlatformTime::Seconds() + 0.2;
			const bool bNow = IsSeen();
			if (bNow != bSeen)
			{
				UE_LOG(LogHarisManners, Display, TEXT("The window %s"), bNow ? TEXT("can be seen again") : TEXT("can't be seen, so it isn't drawn"));
			}
			bSeen = bNow;
		}
		Client->bDisableWorldRendering = bNoView || !bSeen || APanels::AreShown(GetWorld());
	}
	const int32 Wanted = FApp::HasFocus() ? Front : Back;
	if (Wanted != Now)
	{
		Now = Wanted;
		GEngine->SetMaxFPS(Now);
		UE_LOG(LogHarisManners, Display, TEXT("At most %d frames a second"), Now);
	}
}

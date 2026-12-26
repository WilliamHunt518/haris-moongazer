#include "Manners.h"

#include "Engine/Engine.h"
#include "Engine/GameViewportClient.h"
#include "Engine/World.h"
#include "Misc/App.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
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
		Client->bDisableWorldRendering = bNoView || (Window && Window->IsWindowMinimized());
	}
	const int32 Wanted = FApp::HasFocus() ? Front : Back;
	if (Wanted != Now)
	{
		Now = Wanted;
		GEngine->SetMaxFPS(Now);
		UE_LOG(LogHarisManners, Display, TEXT("At most %d frames a second"), Now);
	}
}

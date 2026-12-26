#include "LiveCamera.h"

#include "Async/Async.h"
#include "Cockpit.h"
#include "Components/SceneCaptureComponent2D.h"
#include "Components/StaticMeshComponent.h"
#include "Engine/TextureRenderTarget2D.h"
#include "Manners.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Mast.h"
#include "Panels.h"
#include "Misc/CommandLine.h"
#include "Misc/CoreDelegates.h"
#include "Misc/Parse.h"
#include "Modules/ModuleManager.h"
#include "Place.h"
#include "RHIGPUReadback.h"
#include "RenderingThread.h"
#include "TextureResource.h"
#include "Vehicle.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisCamera, Log, All);

namespace
{
	constexpr int32 Small = 640;            // pixels across
	constexpr double Finer = 4 / 3.0;       // the picture is drawn so much larger and then made smaller, for smooth edges

	bool IsHeat(EStyle Style)
	{
		return Style == EStyle::Thermal || Style == EStyle::ThermalBlack;
	}
}

ALiveCamera::ALiveCamera()
{
	Lens = CreateDefaultSubobject<USceneCaptureComponent2D>(TEXT("Lens"));
	RootComponent = Lens;
	Lens->bCaptureEveryFrame = false;
	Lens->bCaptureOnMovement = false;
	Lens->bAlwaysPersistRenderingState = true; // without it the engine leaves out the exposure and the rain
	Lens->ShowFlags.SetTemporalAA(false);      // nothing of the picture before
	Lens->ShowFlags.SetMotionBlur(false);      // the lens has its own
	Lens->CaptureSource = ESceneCaptureSource::SCS_FinalColorLDR;
	FPostProcessSettings& Settings = Lens->PostProcessSettings;
	Settings.bOverride_AutoExposureMethod = true;
	Settings.AutoExposureMethod = AEM_Manual;
	Settings.bOverride_AutoExposureApplyPhysicalCameraExposure = true;
	Settings.AutoExposureApplyPhysicalCameraExposure = false;
	Settings.bOverride_AutoExposureBias = true;
	Settings.AutoExposureBias = 0; // as the scans
	Settings.BloomIntensity = 3; // for the night
	Desk = MakeShared<FDesk, ESPMode::ThreadSafe>();
	double Fps = 30;
	FParse::Value(FCommandLine::Get(), TEXT("CameraFps="), Fps);
	FullEvery = 1 / FMath::Clamp(Fps, 1.0, 60.0);
}

void ALiveCamera::Report(const FFeed& Feed)
{
	const double Seconds = FPlatformTime::Seconds() - Feed.Began;
	const int32 Made = FMath::Max(1, Feed.Made);
	if (Feed.Taken > 0 && Seconds > 0)
	{
		UE_LOG(LogHarisCamera, Display, TEXT("Camera off: %s %d x %d, %d pictures in %.1f s, %.1f a second, %.0f bytes and %.1f ms of a processor each, sent %.0f ms after it was drawn"), *Feed.Wish.Id, Feed.Wish.Width, Feed.Wish.Height,
			Feed.Taken.load(), Seconds, Feed.Taken / Seconds, Feed.Bytes / Made, 1000 * Feed.Work / Made, 1000 * Feed.Late / Made);
	}
}

void ALiveCamera::EndPlay(const EEndPlayReason::Type Reason)
{
	if (Cockpit)
	{
		Cockpit->Destroy();
	}
	for (const FFeedPtr& Feed : Feeds)
	{
		Report(*Feed);
	}
	FCoreDelegates::OnEndFrame.RemoveAll(this);
	ENQUEUE_RENDER_COMMAND(HarisCameraOff)([Old = Desk](FRHICommandListImmediate&)
	{
		for (FDesk::FTray& Tray : Old->Trays)
		{
			Tray.Copy.Reset();
		}
	});
	Super::EndPlay(Reason);
}

void ALiveCamera::BeginPlay()
{
	Super::BeginPlay();
	// By then the engine has been told to draw the picture, so the copy can be asked for with the same frame
	FCoreDelegates::OnEndFrame.AddUObject(this, &ALiveCamera::Copy);
}

double ALiveCamera::Every(const FWish& Wish) const
{
	return FMath::Max(Wish.Width <= Small ? SmallEvery : FullEvery, Wish.Rate > 0 ? 1 / Wish.Rate : 0);
}

void ALiveCamera::Want(EView InView, const FSeat::FTurn& InTurn, const TArray<FWish>& Wishes, double SmallRate)
{
	bMoved = bMoved && View == InView;
	View = InView;
	Turn = InTurn;
	Turn.Tilt = FMath::Clamp(Turn.Tilt, -90.0, 90.0);
	SmallEvery = FMath::Max(FullEvery, 1 / SmallRate);
	TArray<FFeedPtr> Old = MoveTemp(Feeds);
	FIntPoint Largest(64, 64);
	for (const FWish& Wish : Wishes)
	{
		const int32 Had = Old.IndexOfByPredicate([&Wish](const FFeedPtr& One) { return One->Wish.Id == Wish.Id; });
		FFeedPtr Feed = Had == INDEX_NONE ? MakeShared<FFeed, ESPMode::ThreadSafe>() : Old[Had];
		if (Had != INDEX_NONE)
		{
			Old.RemoveAt(Had);
		}
		Feed->Wish = Wish;
		Feed->Wish.Width = FMath::Clamp(Wish.Width, 64, 1920);
		Feed->Wish.Height = FMath::Clamp(Wish.Height, 64, 1920);
		if (Feed->Wish.Width > Largest.X)
		{
			Largest = FIntPoint(Feed->Wish.Width, Feed->Wish.Height);
		}
		Feeds.Add(Feed);
	}
	for (const FFeedPtr& Feed : Old)
	{
		Report(*Feed);
	}
	Lens->PostProcessSettings.bOverride_BloomIntensity = Feeds[0]->Wish.Style == EStyle::Night;
	const int32 Width = FMath::RoundToInt(Largest.X * Finer / 2) * 2, Height = FMath::RoundToInt(Largest.Y * Finer / 2) * 2;
	if (Film && Film->SizeX == Width && Film->SizeY == Height)
	{
		return;
	}
	// The JPEG is made on a thread that can use this module but not load it
	FModuleManager::Get().LoadModuleChecked(TEXT("ImageWrapper"));
	Film = NewObject<UTextureRenderTarget2D>(this);
	Film->InitCustomFormat(Width, Height, PF_B8G8R8A8, false);
	Lens->TextureTarget = Film;
	Drawn.Reset();
	for (const FFeedPtr& Feed : Feeds)
	{
		Feed->Working = 0; // those on their way have the old size, and are left
	}
	// The copy has the size of the first picture that goes through it
	Desk = MakeShared<FDesk, ESPMode::ThreadSafe>();
}

void ALiveCamera::Expose(float InBias, double InDark)
{
	Bias = InBias;
	Dark = InDark;
}

void ALiveCamera::Fit(const FOptics& InOptics, UMaterialInterface* Made)
{
	Optics = InOptics;
	if (Made && !Sensor)
	{
		Sensor = UMaterialInstanceDynamic::Create(Made, this);
		Lens->PostProcessSettings.AddBlendable(Sensor, 1);
	}
}

void ALiveCamera::Warm(double Day, double Fog, const FVector& Sun)
{
	if (Sensor)
	{
		Sensor->SetScalarParameterValue(TEXT("Day"), Day);
		Sensor->SetScalarParameterValue(TEXT("Fog"), Fog);
		Sensor->SetVectorParameterValue(TEXT("Sun"), FLinearColor(Sun));
	}
}

bool ALiveCamera::IsSmall() const
{
	return !Feeds.ContainsByPredicate([](const FFeedPtr& Feed) { return Feed->Wish.Width > Small; });
}

bool ALiveCamera::IsThermal() const
{
	return Feeds.ContainsByPredicate([](const FFeedPtr& Feed) { return IsHeat(Feed->Wish.Style); });
}

/** How the camera moves, and a little of its own: no mount is perfectly still, least of all one on the frame of a drone. */
void ALiveCamera::Sway(double Now, double Seconds)
{
	if (Seconds <= 0)
	{
		return;
	}
	const FQuat Way = Seat.Way.Quaternion();
	const FVector Pace = (Seat.Eye - LastEye) / Seconds;
	if (!bMoved || Pace.Size() > 60000)
	{
		Going = Spin = FVector::ZeroVector; // it was somewhere else
		bMoved = true;
	}
	else
	{
		FQuat By = Way * LastWay.Inverse();
		By.EnforceShortestArcWith(FQuat::Identity);
		// The news from HARIS comes ten times a second, and its small jumps are nothing that a camera does
		const double Fresh = 1 - FMath::Exp(-Seconds / 0.06);
		Going = FMath::Lerp(Going, Pace, Fresh);
		Spin = FMath::Lerp(Spin, By.ToRotationVector() * (180 / UE_DOUBLE_PI) / Seconds, Fresh);
	}
	LastEye = Seat.Eye;
	LastWay = Way;
	const double Much = (View == EView::Cockpit ? 0.12 : 0.03) * (0.4 + FMath::Min(1.0, Going.Size() / 1500)), T = FMath::Fmod(Now, 1000.0);
	Seat.Way.Pitch += Much * FMath::PerlinNoise1D(T * 3.1);
	Seat.Way.Yaw += Much * FMath::PerlinNoise1D(T * 2.3 + 77);
	Seat.Way.Roll += Much * FMath::PerlinNoise1D(T * 2.7 + 31);
}

void ALiveCamera::Work(const AVehicle* On, const AMast* Mast, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, int32& Room, const decltype(FNegative::Send)& Send)
{
	if (!Film || (!On && !Mast))
	{
		return;
	}
	const double Now = FPlatformTime::Seconds(), Seconds = GetWorld()->GetDeltaSeconds();
	Fetch();
	if (On)
	{
		Seat.Sit(View, Turn, *On, &Place, Seconds);
	}
	else
	{
		Seat.Perch(Mast->GetActorLocation(), Mast->Way(), FMath::Min(Turn.Zoom, Mast->Zoom()), Seconds);
	}
	const bool bInside = On && View == EView::Cockpit && On->IsCrewed();
	if (Cockpit && (!bInside || !Cockpit->Suits(*On)))
	{
		Cockpit->Destroy();
		Cockpit = nullptr;
	}
	if (bInside && !Cockpit)
	{
		Cockpit = GetWorld()->SpawnActor<ACockpit>();
		Cockpit->Fit(*On, false);
	}
	if (Cockpit)
	{
		Cockpit->SetActorLocationAndRotation(Seat.Eye, Seat.Cabin);
		Cockpit->Show(*On, All, Place, Dark);
	}
	Sway(Now, Seconds);
	Next = DBL_MAX;
	for (const FFeedPtr& Feed : Feeds)
	{
		Next = FMath::Min(Next, Feed->Next);
	}
	if (Now >= Next - Seconds / 2 && Room > 0) // with the frame that is nearest to when it is due
	{
		--Room;
		Draw(Now, On, Mast, All, Place);
		Drawn->Send = Send;
	}
}

void ALiveCamera::Show(const FString& Agent, bool bCrewed, TArray<FPane>& To) const
{
	static const TCHAR* const Views[] = { TEXT(""), TEXT("from behind"), TEXT("first person"), TEXT("straight down") };
	static const TCHAR* const Styles[] = { TEXT(""), TEXT("thermal"), TEXT("thermal, black hot"), TEXT("night vision") };
	for (const FFeedPtr& Feed : Feeds)
	{
		const FString From = Agent == TEXT("HUB") ? TEXT("") : bCrewed && View == EView::Cockpit ? TEXT("cockpit") : Views[static_cast<int32>(View)], Style = Styles[static_cast<int32>(Feed->Wish.Style)];
		FPane& Pane = To.AddDefaulted_GetRef();
		Pane.Film = Film;
		Pane.Id = Feed->Wish.Id;
		Pane.Agent = Agent;
		Pane.What = From + (From.IsEmpty() || Style.IsEmpty() ? TEXT("") : TEXT(", ")) + Style;
		Pane.Style = Feed->Wish.Style;
		Pane.bSmall = Feed->Wish.Width <= 640;
		Pane.Dark = Dark;
		Pane.View = View;
		Pane.Way = Seat.Way;
		Pane.Field = Seat.Field;
	}
}

void ALiveCamera::Draw(double Now, const AVehicle* On, const AMast* Mast, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place)
{
	Drawn = MakeShared<FNegative, ESPMode::ThreadSafe>();
	for (const FFeedPtr& Feed : Feeds)
	{
		// In step with the clock, but without hurrying to catch up after a delay
		const double Step = Every(Feed->Wish);
		if (Now >= Feed->Next - FullEvery / 2)
		{
			Feed->Next = Now - Feed->Next > Step ? Now + Step : Feed->Next + Step;
			if (Feed->Working < 4)
			{
				++Feed->Working;
				Drawn->Takes.Add({ Feed, Feed->Wish });
			}
		}
	}
	Lens->SetWorldLocationAndRotation(Seat.Eye, Seat.Way);
	Lens->FOVAngle = Seat.Field;
	Lens->HiddenActors.Empty();
	Lens->HiddenComponents.Empty();
	if (Mast)
	{
		Lens->HiddenActors.Add(const_cast<AMast*>(Mast));
	}
	if (On && !Seat.bOwnShown)
	{
		Lens->HiddenActors.Add(const_cast<AVehicle*>(On));
	}
	ACockpit::HideAll(GetWorld(), Lens->HiddenActors, Cockpit);
	if (On && View == EView::Cockpit)
	{
		for (UStaticMeshComponent* Blade : On->Solid())
		{
			Lens->HiddenComponents.Add(Blade);
		}
	}
	// The camera sees that its last picture was too light or too dark, and makes up for some of it, but not at once
	const float Light = Desk->Light;
	if (Light < 0)
	{
		Opened = 0;
	}
	else
	{
		const double Outside = 2.2 * FMath::Log2(FMath::Max(0.02, Light) / 0.45) - Opened;
		const double Wanted = FMath::Clamp(-Outside, -1.5, 1.5) * 0.7 * Optics.Exposure;
		Opened = FMath::Lerp(Wanted, Opened, FMath::Exp(-FMath::Clamp(Now - Drew, 0.0, 0.5) / 0.6));
	}
	Drew = Now;
	Lens->PostProcessSettings.AutoExposureBias = Bias + Opened;
	if (Sensor)
	{
		FOptics::FShot Shot;
		Shot.Way = Seat.Way;
		Shot.Going = Going;
		Shot.Spin = Spin;
		Shot.Dark = Dark;
		Shot.Field = Seat.Field;
		Shot.Aspect = static_cast<double>(Film->SizeX) / Film->SizeY;
		Shot.Near = Seat.Near;
		Shot.Seed = static_cast<float>(FMath::Fmod(Now, 100.0) * 60);
		Shot.bHeat = IsThermal();
		Shot.bLive = true;
		Optics.Put(Sensor, Shot);
	}
	if (AManners::IsWorldShown(GetWorld()))
	{
		Lens->CaptureSceneDeferred();
	}
	else
	{
		Lens->CaptureScene();
	}
	// Where it was in the picture, for what the page draws over it, also when that is a little ahead of HARIS (FForesight)
	double Lat, Lng, Height;
	Place.Whereabouts(Seat.Eye, Lat, Lng, Height);
	Drawn->From = FString::Printf(TEXT("\"lat\": %.8f, \"lng\": %.8f, \"height\": %.2f, \"heading\": %.2f, \"tilt\": %.2f, \"fov\": %.2f, \"roll\": %.2f"),
		Lat, Lng, Height, FRotator::ClampAxis(Seat.Way.Yaw + 90), -FRotator::NormalizeAxis(Seat.Way.Pitch), Seat.Field, FRotator::NormalizeAxis(Seat.Way.Roll));
	// And where the others were in it, for their names: those ahead of the camera and within 500 m
	FString Seen;
	for (const auto& [Id, Other] : All)
	{
		const FVector To = Other->GetActorLocation() - Lens->GetComponentLocation();
		if (Other != On && To.Size() < 50000 && (To | Lens->GetForwardVector()) > 0)
		{
			Place.Whereabouts(Other->GetActorLocation(), Lat, Lng, Height);
			Seen += FString::Printf(TEXT("%s{\"id\": \"%s\", \"lat\": %.8f, \"lng\": %.8f, \"height\": %.2f}"), Seen.IsEmpty() ? TEXT("") : TEXT(", "), *Id.ReplaceCharWithEscapedChar(), Lat, Lng, Height);
		}
	}
	Drawn->From += TEXT(", \"seen\": [") + Seen + TEXT("]");
	Drawn->Drawn = Now;
	Drawn->Number = ++Number;
	Drawn->Dark = Dark;
	Drawn->Noise = Optics.Noise;
	Drawn->Size = FIntPoint(Film->SizeX, Film->SizeY);
}

void ALiveCamera::Copy()
{
	if (!Drawn)
	{
		return;
	}
	for (FDesk::FTray& Tray : Desk->Trays)
	{
		if (Tray.bBusy)
		{
			continue;
		}
		Tray.Picture = MoveTemp(Drawn);
		Drawn.Reset();
		Tray.bBusy = true;
		ENQUEUE_RENDER_COMMAND(HarisCameraCopy)([Mine = Desk, &Tray, From = Film->GameThread_GetRenderTargetResource()](FRHICommandListImmediate& RHICmdList)
		{
			FRHITexture* Texture = From->GetRenderTargetTexture();
			if (!Tray.Copy)
			{
				Tray.Copy = MakeUnique<FRHIGPUTextureReadback>(TEXT("HarisCamera"));
			}
			RHICmdList.Transition(FRHITransitionInfo(Texture, ERHIAccess::Unknown, ERHIAccess::CopySrc));
			Tray.Copy->EnqueueCopy(RHICmdList, Texture);
			RHICmdList.Transition(FRHITransitionInfo(Texture, ERHIAccess::CopySrc, ERHIAccess::SRVMask));
		});
		return;
	}
	for (const FNegative::FTake& Take : Drawn->Takes)
	{
		--Take.Feed->Working;
	}
	Drawn.Reset();
}

void ALiveCamera::Fetch()
{
	ENQUEUE_RENDER_COMMAND(HarisCameraFetch)([Mine = Desk](FRHICommandListImmediate&)
	{
		for (FDesk::FTray& Tray : Mine->Trays)
		{
			if (!Tray.bBusy || !Tray.Copy || !Tray.Copy->IsReady())
			{
				continue;
			}
			const TSharedPtr<FNegative, ESPMode::ThreadSafe> Picture = MoveTemp(Tray.Picture);
			const int32 Width = Picture->Size.X, Height = Picture->Size.Y;
			int32 Pitch = 0, Rows = 0;
			if (const FColor* From = static_cast<const FColor*>(Tray.Copy->Lock(Pitch, &Rows)))
			{
				if (Pitch >= Width && Rows >= Height)
				{
					Picture->Pixels.SetNumUninitialized(Width * Height);
					for (int32 Row = 0; Row < Height; ++Row)
					{
						FMemory::Memcpy(&Picture->Pixels[Row * Width], From + Row * Pitch, Width * sizeof(FColor));
					}
				}
				Tray.Copy->Unlock();
			}
			// Free for the next one while the JPEG is made
			Tray.bBusy = false;
			Async(EAsyncExecution::ThreadPool, [Mine, Picture]
			{
				if (Picture->Pixels.IsEmpty())
				{
					for (const FNegative::FTake& Take : Picture->Takes)
					{
						--Take.Feed->Working;
					}
					return;
				}
				Picture->Light = &Mine->Light;
				Develop::All(*Picture);
			});
		}
	});
}

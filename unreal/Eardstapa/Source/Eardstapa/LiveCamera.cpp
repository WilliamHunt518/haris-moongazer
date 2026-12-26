#include "LiveCamera.h"

#include "Async/Async.h"
#include "Cockpit.h"
#include "Components/SceneCaptureComponent2D.h"
#include "Components/StaticMeshComponent.h"
#include "Engine/TextureRenderTarget2D.h"
#include "ImageUtils.h"
#include "Manners.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/Base64.h"
#include "Modules/ModuleManager.h"
#include "Place.h"
#include "RHIGPUReadback.h"
#include "RenderingThread.h"
#include "TextureResource.h"
#include "Vehicle.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisCamera, Log, All);

namespace
{
	constexpr double FullEvery = 1 / 20.0;      // seconds
	constexpr double SmallEvery = 1 / 5.0;  // for the small pictures from the wingmen
	constexpr int32 Small = 640;            // pixels across
	constexpr int32 Quality = 75;
}

ALiveCamera::ALiveCamera()
{
	Lens = CreateDefaultSubobject<USceneCaptureComponent2D>(TEXT("Lens"));
	RootComponent = Lens;
	Lens->bCaptureEveryFrame = false;
	Lens->bCaptureOnMovement = false;
	Lens->bAlwaysPersistRenderingState = true; // it is a film, so each picture can build on the last
	Lens->CaptureSource = ESceneCaptureSource::SCS_FinalColorLDR;
	FPostProcessSettings& Settings = Lens->PostProcessSettings;
	Settings.bOverride_AutoExposureMethod = true;
	Settings.AutoExposureMethod = AEM_Manual;
	Settings.bOverride_AutoExposureApplyPhysicalCameraExposure = true;
	Settings.AutoExposureApplyPhysicalCameraExposure = false;
	Settings.bOverride_AutoExposureBias = true;
	Settings.AutoExposureBias = 0; // as the scans
	Settings.bOverride_MotionBlurAmount = true;
	Settings.MotionBlurAmount = 0;
	Settings.BloomIntensity = 3; // for the night
	Desk = MakeShared<FDesk, ESPMode::ThreadSafe>();
}

void ALiveCamera::EndPlay(const EEndPlayReason::Type Reason)
{
	if (Cockpit)
	{
		Cockpit->Destroy();
	}
	const double Seconds = FPlatformTime::Seconds() - Began;
	if (Taken > 0 && Seconds > 0)
	{
		UE_LOG(LogHarisCamera, Display, TEXT("Camera off: %d x %d, %d pictures in %.1f s, %.1f a second"), Film->SizeX, Film->SizeY, Taken, Seconds, Taken / Seconds);
	}
	ENQUEUE_RENDER_COMMAND(HarisCameraOff)([Old = Desk](FRHICommandListImmediate&)
	{
		for (FDesk::FTray& Tray : Old->Trays)
		{
			Tray.Copy.Reset();
		}
	});
	Super::EndPlay(Reason);
}

void ALiveCamera::Want(EView InView, const FSeat::FTurn& InTurn, int32 Width, int32 Height)
{
	View = InView;
	Turn = InTurn;
	Turn.Tilt = FMath::Clamp(Turn.Tilt, -90.0, 90.0);
	Width = FMath::Clamp(Width, 64, 1920);
	Height = FMath::Clamp(Height, 64, 1920);
	if (Film && Film->SizeX == Width && Film->SizeY == Height)
	{
		return;
	}
	// The JPEG is made on a thread that can use this module but not load it
	FModuleManager::Get().LoadModuleChecked(TEXT("ImageWrapper"));
	Film = NewObject<UTextureRenderTarget2D>(this);
	Film->InitCustomFormat(Width, Height, PF_B8G8R8A8, false);
	Lens->TextureTarget = Film;
	bDrawn = false;
	// The copy has the size of the first picture that goes through it
	ENQUEUE_RENDER_COMMAND(HarisCameraSize)([Mine = Desk](FRHICommandListImmediate&)
	{
		for (FDesk::FTray& Tray : Mine->Trays)
		{
			Tray.Copy.Reset();
			Tray.bBusy = false;
		}
	});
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
	}
}

void ALiveCamera::Heat(UMaterialInterface* Picture, UMaterialInterface* Dry)
{
	FPostProcessSettings& Settings = Lens->PostProcessSettings;
	Settings.WeightedBlendables.Array.Empty();
	if (Picture)
	{
		Settings.AddBlendable(Picture, 1);
		if (Dry)
		{
			Settings.AddBlendable(Dry, 1);
		}
	}
	if (Sensor)
	{
		Settings.AddBlendable(Sensor, 1);
	}
	bThermal = Picture != nullptr;
}

void ALiveCamera::Be(EStyle InStyle)
{
	Style = InStyle;
	Lens->PostProcessSettings.bOverride_BloomIntensity = Style == EStyle::Night;
}

bool ALiveCamera::IsSmall() const
{
	return Film && Film->SizeX <= Small;
}

bool ALiveCamera::IsThermal() const
{
	return bThermal;
}

void ALiveCamera::Work(const AVehicle* Vehicle, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, int32& Room, TFunctionRef<void(const FString& Body)> Send)
{
	if (!Film || !Vehicle)
	{
		return;
	}
	const double Now = FPlatformTime::Seconds();
	if (bDrawn)
	{
		bDrawn = false;
		Copy();
	}
	Fetch();
	Seat.Sit(View, Turn, *Vehicle, &Place, GetWorld()->GetDeltaSeconds());
	if (Cockpit && !Cockpit->Suits(*Vehicle))
	{
		Cockpit->Destroy();
		Cockpit = nullptr;
	}
	const bool bInside = View == EView::Cockpit && Vehicle->IsCrewed();
	if (bInside && !Cockpit)
	{
		Cockpit = GetWorld()->SpawnActor<ACockpit>();
		Cockpit->Fit(*Vehicle, false);
	}
	else if (!bInside && Cockpit)
	{
		Cockpit->Destroy();
		Cockpit = nullptr;
	}
	if (Cockpit)
	{
		Cockpit->SetActorLocationAndRotation(Seat.Eye, Seat.Cabin);
		Cockpit->Show(*Vehicle, All, Place, Dark);
	}
	if (Now >= Next - GetWorld()->GetDeltaSeconds() / 2 && Room > 0) // with the frame that is nearest to when it is due
	{
		--Room;
		const double Every = IsSmall() ? SmallEvery : FullEvery;
		// In step with the clock, but without hurrying to catch up after a delay
		Next = Now - Next > Every ? Now + Every : Next + Every;
		Lens->SetWorldLocationAndRotation(Seat.Eye, Seat.Way);
		Lens->FOVAngle = Seat.Field;
		Lens->HiddenActors.Empty();
		if (!Seat.bOwnShown)
		{
			Lens->HiddenActors.Add(const_cast<AVehicle*>(Vehicle));
		}
		ACockpit::HideAll(GetWorld(), Lens->HiddenActors, Cockpit);
		Lens->HiddenComponents.Empty();
		if (View == EView::Cockpit)
		{
			for (UStaticMeshComponent* Blade : Vehicle->Solid())
			{
				Lens->HiddenComponents.Add(Blade);
			}
		}
		// The camera sees that its last picture was too light or too dark, and makes up for some of it, but not at once
		const float Light = Desk->Light;
		if (bThermal || Light < 0)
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
			Optics.Put(Sensor, { Seat.Way, Vehicle->Going(), Vehicle->Swinging(), Dark, Seat.Field, static_cast<double>(Film->SizeX) / Film->SizeY, Seat.Near, static_cast<float>(FMath::Fmod(Now, 100.0) * 60), Style });
		}
		if (AManners::IsWorldShown(GetWorld()))
		{
			Lens->CaptureSceneDeferred();
		}
		else
		{
			Lens->CaptureScene();
		}
		double Lat, Lng, Height;
		Place.Whereabouts(Seat.Eye, Lat, Lng, Height);
		From = FString::Printf(TEXT("\"lat\": %.8f, \"lng\": %.8f, \"height\": %.2f, \"heading\": %.2f, \"tilt\": %.2f, \"fov\": %.2f, \"roll\": %.2f"),
			Lat, Lng, Height, FRotator::ClampAxis(Seat.Way.Yaw + 90), -FRotator::NormalizeAxis(Seat.Way.Pitch), Seat.Field, FRotator::NormalizeAxis(Seat.Way.Roll));
		// And where the others were in it, for their names: those ahead of the camera and within 500 m
		FString Seen;
		for (const auto& [Id, Other] : All)
		{
			const FVector To = Other->GetActorLocation() - Lens->GetComponentLocation();
			if (Other != Vehicle && To.Size() < 50000 && (To | Lens->GetForwardVector()) > 0)
			{
				Place.Whereabouts(Other->GetActorLocation(), Lat, Lng, Height);
				Seen += FString::Printf(TEXT("%s{\"id\": \"%s\", \"lat\": %.8f, \"lng\": %.8f, \"height\": %.2f}"), Seen.IsEmpty() ? TEXT("") : TEXT(", "), *Id.ReplaceCharWithEscapedChar(), Lat, Lng, Height);
			}
		}
		From += TEXT(", \"seen\": [") + Seen + TEXT("]");
		bDrawn = true;
	}
	if (!bSending)
	{
		FString Body;
		{
			FScopeLock Hold(&Desk->Lock);
			Swap(Body, Desk->Body);
		}
		if (!Body.IsEmpty())
		{
			bSending = true;
			Send(Body);
		}
	}
}

void ALiveCamera::Sent(bool bTaken)
{
	bSending = false;
	if (bTaken)
	{
		if (Taken++ == 0)
		{
			Began = FPlatformTime::Seconds();
		}
	}
}

void ALiveCamera::Copy()
{
	for (FDesk::FTray& Tray : Desk->Trays)
	{
		if (Tray.bBusy)
		{
			continue;
		}
		Tray.From = From;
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
}

void ALiveCamera::Fetch()
{
	ENQUEUE_RENDER_COMMAND(HarisCameraFetch)([Mine = Desk, Width = Film->SizeX, Height = Film->SizeY](FRHICommandListImmediate&)
	{
		FDesk::FTray* Ready = nullptr;
		for (FDesk::FTray& Tray : Mine->Trays)
		{
			if (Tray.bBusy && Tray.Copy && Tray.Copy->IsReady())
			{
				Ready = &Tray;
				break;
			}
		}
		if (!Ready)
		{
			return;
		}
		int32 Pitch = 0, Rows = 0;
		TArray<FColor> Pixels;
		if (const FColor* From = static_cast<const FColor*>(Ready->Copy->Lock(Pitch, &Rows)))
		{
			if (Pitch >= Width && Rows >= Height)
			{
				Pixels.SetNumUninitialized(Width * Height);
				for (int32 Row = 0; Row < Height; ++Row)
				{
					FMemory::Memcpy(&Pixels[Row * Width], From + Row * Pitch, Width * sizeof(FColor));
				}
			}
			Ready->Copy->Unlock();
		}
		FString Where = MoveTemp(Ready->From);
		// Free for the next one while the JPEG is made
		Ready->bBusy = false;
		if (Pixels.IsEmpty())
		{
			return;
		}
		Async(EAsyncExecution::ThreadPool, [Mine, Width, Height, Where = MoveTemp(Where), Pixels = MoveTemp(Pixels)]() mutable
		{
			int64 Sum = 0;
			for (FColor& Pixel : Pixels)
			{
				Pixel.A = 255;
				Sum += Pixel.G;
			}
			Mine->Light = Sum / 255.f / Pixels.Num();
			TArray64<uint8> Jpeg;
			if (FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), Width, Height), Quality))
			{
				FString Body = TEXT("{") + Where + TEXT(", \"picture\": \"") + FBase64::Encode(Jpeg.GetData(), static_cast<uint32>(Jpeg.Num())) + TEXT("\"}");
				FScopeLock Hold(&Mine->Lock);
				Mine->Body = MoveTemp(Body);
			}
		});
	});
}

#include "Film.h"

#include "Async/Async.h"
#include "Engine/Engine.h"
#include "Engine/GameViewportClient.h"
#include "FrameGrabber.h"
#include "HAL/FileManager.h"
#include "ImageUtils.h"
#include "Misc/CommandLine.h"
#include "Misc/DateTime.h"
#include "Misc/FileHelper.h"
#include "Misc/Parse.h"
#include "Modules/ModuleManager.h"
#include "Slate/SceneViewport.h"
#include "Widgets/SViewport.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisFilm, Log, All);

namespace
{
	constexpr int32 PerSecond = 30;

	struct FNumber : IFramePayload
	{
		explicit FNumber(int32 In) : Number(In) {}
		int32 Number;
	};
}

AFilm::AFilm()
{
	PrimaryActorTick.bCanEverTick = true;
}

void AFilm::BeginPlay()
{
	Super::BeginPlay();
	if (!FParse::Value(FCommandLine::Get(), TEXT("Film="), Folder))
	{
		SetActorTickEnabled(false);
		return;
	}
	IFileManager::Get().MakeDirectory(*Folder, true);
	FModuleManager::Get().LoadModuleChecked(TEXT("ImageWrapper")); // for the threads that make the JPEGs, which can't load it
	GEngine->SetMaxFPS(PerSecond);
}

void AFilm::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	if (!Grabber)
	{
		UGameViewportClient* Client = GEngine->GameViewport;
		const TSharedPtr<SViewport> Widget = Client ? Client->GetGameViewportWidget() : nullptr;
		const TSharedPtr<FSceneViewport> Window = Widget ? StaticCastSharedPtr<FSceneViewport>(Widget->GetViewportInterface().Pin()) : nullptr;
		if (!Window || Window->GetSizeXY().X < 64)
		{
			return;
		}
		Grabber = MakeShared<FFrameGrabber>(Window.ToSharedRef(), Window->GetSizeXY());
		Grabber->StartCapturingFrames();
		Began = FPlatformTime::Seconds();
		UE_LOG(LogHarisFilm, Display, TEXT("Filming to %s from %.3f"), *Folder, (FDateTime::UtcNow() - FDateTime(1970, 1, 1)).GetTotalSeconds());
	}
	// The next number, unless the clock is well away from it: the window's own thirtieths of a second are not quite regular
	const double Due = (FPlatformTime::Seconds() - Began) * PerSecond;
	const int32 Number = FMath::Abs(Due - (Last + 1)) < 0.9 ? Last + 1 : FMath::RoundToInt32(Due);
	if (Number > Last)
	{
		Last = Number;
		Grabber->CaptureThisFrame(MakeShared<FNumber, ESPMode::ThreadSafe>(Number));
	}
	Save();
}

void AFilm::Save()
{
	for (FCapturedFrameData& Frame : Grabber->GetCapturedFrames())
	{
		const FNumber* Which = Frame.GetPayload<FNumber>();
		if (!Which)
		{
			continue;
		}
		Async(EAsyncExecution::ThreadPool, [File = FString::Printf(TEXT("%s/%06d.jpg"), *Folder, Which->Number), Size = Frame.BufferSize, Pixels = MoveTemp(Frame.ColorBuffer)]() mutable
		{
			for (FColor& Pixel : Pixels)
			{
				Pixel.A = 255;
			}
			TArray64<uint8> Jpeg;
			if (FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), Size.X, Size.Y), 93))
			{
				FFileHelper::SaveArrayToFile(Jpeg, *File);
			}
		});
	}
}

void AFilm::EndPlay(const EEndPlayReason::Type Reason)
{
	if (Grabber)
	{
		Grabber->Shutdown();
		Grabber.Reset();
	}
	Super::EndPlay(Reason);
}

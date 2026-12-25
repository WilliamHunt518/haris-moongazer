#include "Companion.h"

#include "Components/DirectionalLightComponent.h"
#include "Components/ExponentialHeightFogComponent.h"
#include "Components/PostProcessComponent.h"
#include "Components/SceneCaptureComponent2D.h"
#include "Components/SkyAtmosphereComponent.h"
#include "Components/SkyLightComponent.h"
#include "Components/StaticMeshComponent.h"
#include "Dom/JsonObject.h"
#include "Engine/Engine.h"
#include "Engine/StaticMesh.h"
#include "Engine/TextureRenderTarget2D.h"
#include "Engine/World.h"
#include "GameFramework/Pawn.h"
#include "GameFramework/PlayerController.h"
#include "HttpModule.h"
#include "ImageUtils.h"
#include "Interfaces/IHttpResponse.h"
#include "Kismet/GameplayStatics.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/Base64.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "LiveCamera.h"
#include "Misc/Paths.h"
#include "Place.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"
#include "Vehicle.h"

DEFINE_LOG_CATEGORY_STATIC(LogHaris, Log, All);

namespace
{
	constexpr float FieldOfView = 70;   // degrees, across: as in tools/world/test_companion.py
	constexpr double MarkerMetres = 2;  // a target is a plain block until it is decided what targets look like
	constexpr double NewsEvery = 0.1;   // seconds

	void OpenEyes(FPostProcessSettings& Settings)
	{
		// The same exposure always, or the first picture after a while would be too dark or too light
		Settings.bOverride_AutoExposureMethod = true;
		Settings.AutoExposureMethod = AEM_Manual;
		Settings.bOverride_AutoExposureApplyPhysicalCameraExposure = true;
		Settings.AutoExposureApplyPhysicalCameraExposure = false;
		Settings.bOverride_AutoExposureBias = true;
		Settings.AutoExposureBias = 0;
	}
}

ACompanion::ACompanion()
{
	PrimaryActorTick.bCanEverTick = true;
	PrimaryActorTick.TickGroup = TG_PostPhysics; // after the vehicles have moved, for Chase
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
	Camera = CreateDefaultSubobject<USceneCaptureComponent2D>(TEXT("Camera"));
	Camera->SetupAttachment(RootComponent);
	Camera->bCaptureEveryFrame = false;
	Camera->bCaptureOnMovement = false;
	Camera->CaptureSource = ESceneCaptureSource::SCS_FinalColorLDR;
	Camera->FOVAngle = FieldOfView;
	OpenEyes(Camera->PostProcessSettings);
}

void ACompanion::BeginPlay()
{
	Super::BeginPlay();
	Haris = TEXT("http://localhost:44101");
	FParse::Value(FCommandLine::Get(), TEXT("Haris="), Haris);
	// The project is in unreal/Eardstapa of the HARIS repository
	Places = FPaths::ConvertRelativePathToFull(FPaths::ProjectDir() / TEXT("../../local-data/world"));
	FParse::Value(FCommandLine::Get(), TEXT("Places="), Places);
	FParse::Value(FCommandLine::Get(), TEXT("Follow="), Follow);
	MakeLight();
}

void ACompanion::EndPlay(const EEndPlayReason::Type Reason)
{
	if (!Token.IsEmpty())
	{
		Ask(TEXT("DELETE"), TEXT("/companion"), FString(), nullptr);
	}
	Super::EndPlay(Reason);
}

void ACompanion::MakeLight()
{
	UDirectionalLightComponent* Sun = NewObject<UDirectionalLightComponent>(this);
	Sun->SetMobility(EComponentMobility::Movable);
	Sun->SetupAttachment(RootComponent);
	Sun->SetWorldRotation(FRotator(-42, -60, 0)); // a south-westerly afternoon
	Sun->SetIntensity(3);
	Sun->bAtmosphereSunLight = true;
	Sun->LightSourceAngle = 2.f; // wider than the real sun's 0.5: softer edges to the shadows
	Sun->RegisterComponent();
	USkyAtmosphereComponent* Air = NewObject<USkyAtmosphereComponent>(this);
	Air->SetupAttachment(RootComponent);
	// The sun here is far dimmer than the real one, to suit the exposure; without this the sky is that of dusk
	Air->SkyLuminanceFactor = FLinearColor(3.6f, 3.1f, 2.5f);
	Air->RegisterComponent();
	USkyLightComponent* Sky = NewObject<USkyLightComponent>(this);
	Sky->SetMobility(EComponentMobility::Movable);
	Sky->SetupAttachment(RootComponent);
	Sky->bRealTimeCapture = true;
	Sky->RegisterComponent();
	UExponentialHeightFogComponent* Haze = NewObject<UExponentialHeightFogComponent>(this);
	Haze->SetupAttachment(RootComponent);
	// Enough to pale the far side of the place, not to hide it
	Haze->SetFogDensity(0.009f);
	Haze->SetFogHeightFalloff(0.05f);
	Haze->SetStartDistance(8000); // none between a low drone and the ground under it
	Haze->SetFogInscatteringColor(FLinearColor(0.16f, 0.2f, 0.25f));
	Haze->RegisterComponent();
	// A steady exposure for the window too, but lighter: the same numbers come out darker there than in the scans
	UPostProcessComponent* Eyes = NewObject<UPostProcessComponent>(this);
	Eyes->SetupAttachment(RootComponent);
	Eyes->bUnbound = true;
	OpenEyes(Eyes->Settings);
	Eyes->Settings.AutoExposureBias = 1.2f;
	Eyes->RegisterComponent();
}

void ACompanion::Say(const FString& Text, bool bWrong) const
{
	if (bWrong)
	{
		UE_LOG(LogHaris, Warning, TEXT("%s"), *Text);
	}
	else
	{
		UE_LOG(LogHaris, Display, TEXT("%s"), *Text);
	}
	if (GEngine)
	{
		GEngine->AddOnScreenDebugMessage(1, 6.f, bWrong ? FColor::Orange : FColor::White, Text);
	}
}

void ACompanion::Wait(const FString& Why)
{
	Say(Why, true);
	AskAgain = FPlatformTime::Seconds() + 1;
}

// ----- Talking to HARIS -----

void ACompanion::Ask(const FString& Verb, const FString& Path, const FString& Body, FAnswer Answer)
{
	const TSharedRef<IHttpRequest, ESPMode::ThreadSafe> Request = FHttpModule::Get().CreateRequest();
	Request->SetURL(Haris + Path);
	Request->SetVerb(Verb);
	Request->SetHeader(TEXT("X-Companion"), TEXT("1"));
	Request->SetHeader(TEXT("Content-Type"), TEXT("application/json"));
	Request->SetTimeout(10);
	if (!Token.IsEmpty())
	{
		Request->SetHeader(TEXT("X-Companion-Token"), Token);
	}
	if (!Body.IsEmpty())
	{
		Request->SetContentAsString(Body);
	}
	if (Answer)
	{
		TWeakObjectPtr<ACompanion> Me(this);
		Request->OnProcessRequestComplete().BindLambda([Me, Answer](FHttpRequestPtr, FHttpResponsePtr Response, bool bWorked)
		{
			if (!Me.IsValid())
			{
				return;
			}
			TSharedPtr<FJsonObject> Json;
			if (bWorked && Response.IsValid())
			{
				const TSharedRef<TJsonReader<>> Reader = TJsonReaderFactory<>::Create(Response->GetContentAsString());
				FJsonSerializer::Deserialize(Reader, Json);
			}
			Answer(bWorked && Response.IsValid() ? Response->GetResponseCode() : 0, Json);
		});
	}
	Request->ProcessRequest();
}

void ACompanion::Connect()
{
	bAsking = true;
	Ask(TEXT("POST"), TEXT("/companion"), TEXT("{\"protocol\": 1, \"name\": \"Eardstapa\"}"), [this](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		bAsking = false;
		if (Status == 200 && Body.IsValid())
		{
			Token = Body->GetStringField(TEXT("token"));
			Mission = -1;
			Say(TEXT("Connected to ") + Haris);
		}
		else
		{
			Wait(Status == 0 ? TEXT("No answer from HARIS at ") + Haris : Status == 409 ? FString(TEXT("Another companion is connected to HARIS")) : FString::Printf(TEXT("HARIS said %d"), Status));
		}
	});
}

void ACompanion::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	Chase();
	WorkCameras();
	const double Now = FPlatformTime::Seconds();
	if (bAsking || Now < AskAgain)
	{
		return;
	}
	if (Token.IsEmpty())
	{
		Connect();
		return;
	}
	AskAgain = Now + NewsEvery;
	bAsking = true;
	Ask(TEXT("GET"), TEXT("/companion/update"), FString(), [this](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		bAsking = false;
		if (Status == 200 && Body.IsValid())
		{
			ReadUpdate(Body);
			return;
		}
		Token.Empty();
		DropCameras();
		Wait(Status == 401 ? FString(TEXT("HARIS restarted: connecting again")) : FString::Printf(TEXT("Lost HARIS (%d)"), Status));
	});
}

void ACompanion::Chase()
{
	const TObjectPtr<AVehicle>* Vehicle = Vehicles.Find(Follow);
	APawn* Viewer = UGameplayStatics::GetPlayerPawn(this, 0);
	APlayerController* Player = UGameplayStatics::GetPlayerController(this, 0);
	if (!Vehicle || !Viewer || !Player)
	{
		return;
	}
	// Pulled along as on a rope, so it is behind the way the vehicle goes, whichever way the vehicle points
	const FVector At = (*Vehicle)->GetActorLocation();
	const FVector Behind = (Viewer->GetActorLocation() - At).GetSafeNormal2D() * 1200;
	const FVector Eye = At + Behind + FVector(0, 0, 900);
	Viewer->SetActorLocation(Eye);
	Player->SetControlRotation((At - Eye).Rotation());
}

void ACompanion::ReadUpdate(const TSharedPtr<FJsonObject>& Update)
{
	const int32 NewMission = Update->GetIntegerField(TEXT("mission")), NewTargets = Update->GetIntegerField(TEXT("targets"));
	if (NewMission != Mission || NewTargets != TargetCount)
	{
		bAsking = true;
		Ask(TEXT("GET"), TEXT("/companion/world"), FString(), [this, NewMission, NewTargets](int32 Status, const TSharedPtr<FJsonObject>& Body)
		{
			bAsking = false;
			if (Status != 200 || !Body.IsValid())
			{
				Wait(FString::Printf(TEXT("HARIS didn't say what the place is (%d)"), Status));
				return;
			}
			if (NewMission != Mission)
			{
				Done.Empty();
			}
			Mission = NewMission;
			TargetCount = NewTargets;
			ReadWorld(Body);
		});
		return;
	}
	if (!Place)
	{
		return;
	}

	TSet<FString> Seen;
	for (const TSharedPtr<FJsonValue>& Value : Update->GetArrayField(TEXT("vehicles")))
	{
		const TSharedPtr<FJsonObject> V = Value->AsObject();
		const FString Id = V->GetStringField(TEXT("id"));
		Seen.Add(Id);
		TObjectPtr<AVehicle>& Vehicle = Vehicles.FindOrAdd(Id);
		if (!Vehicle)
		{
			Vehicle = GetWorld()->SpawnActor<AVehicle>();
			Vehicle->Shape(V->GetStringField(TEXT("kind")));
		}
		Vehicle->MoveTo(Place->Locate(V->GetNumberField(TEXT("lat")), V->GetNumberField(TEXT("lng")), V->GetNumberField(TEXT("height"))), V->GetNumberField(TEXT("heading")) - 90);
	}
	for (auto It = Vehicles.CreateIterator(); It; ++It)
	{
		if (!Seen.Contains(It.Key()))
		{
			It.Value()->Destroy();
			It.RemoveCurrent();
		}
	}
	ReadCameras(Update);
	for (const TSharedPtr<FJsonValue>& Value : Update->GetArrayField(TEXT("scans")))
	{
		const TSharedPtr<FJsonObject> Scan = Value->AsObject();
		const FString Id = Scan->GetStringField(TEXT("id"));
		if (!Done.Contains(Id))
		{
			Done.Add(Id);
			TakeScan(Scan);
			return; // one at a time, so that the picture on the screen doesn't stick
		}
	}
}

// ----- The place -----

void ACompanion::ReadWorld(const TSharedPtr<FJsonObject>& World)
{
	FString Terrain;
	World->TryGetStringField(TEXT("terrain"), Terrain);
	const FString Name = FPaths::GetBaseFilename(Terrain);
	const TSharedPtr<FJsonObject> Centre = World->GetObjectField(TEXT("centre"));
	const double Lat = Centre->GetNumberField(TEXT("lat")), Lng = Centre->GetNumberField(TEXT("lng"));
	if (!Place || Name.IsEmpty() || Name != PlaceName)
	{
		if (Place)
		{
			Place->Destroy();
		}
		Place = GetWorld()->SpawnActor<APlace>();
		PlaceName = Name;
		FString Why = TEXT("This scenario has no terrain file: the ground is flat");
		if (Name.IsEmpty() || !Place->Load(Places / Name / TEXT("place.bin"), Why))
		{
			Say(Why, true);
			Place->MakeFlat(Lat, Lng);
		}
		// Look at the middle of the mission from the south
		if (APawn* Viewer = UGameplayStatics::GetPlayerPawn(this, 0))
		{
			Viewer->SetActorLocation(Place->Locate(Lat, Lng, 70) + FVector(0, 15000, 0));
			if (APlayerController* Player = UGameplayStatics::GetPlayerController(this, 0))
			{
				Player->SetControlRotation(FRotator(-22, -90, 0));
			}
		}
	}

	for (AActor* Marker : Markers)
	{
		Marker->Destroy();
	}
	Markers.Empty();
	for (const TSharedPtr<FJsonValue>& Value : World->GetArrayField(TEXT("targets")))
	{
		const TSharedPtr<FJsonObject> Target = Value->AsObject();
		bool bReal = false; // not every kind of target says
		Target->TryGetBoolField(TEXT("real"), bReal);
		AActor* Marker = GetWorld()->SpawnActor<AActor>();
		UStaticMeshComponent* Block = NewObject<UStaticMeshComponent>(Marker);
		Block->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Cube.Cube")));
		UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Marker);
		Material->SetVectorParameterValue(TEXT("Color"), bReal ? FLinearColor(0.85f, 0.2f, 0.02f) : FLinearColor(0.3f, 0.3f, 0.3f));
		Block->SetMaterial(0, Material);
		Block->SetCollisionEnabled(ECollisionEnabled::NoCollision);
		Marker->SetRootComponent(Block);
		Block->RegisterComponent();
		Marker->SetActorLocation(Place->Locate(Target->GetNumberField(TEXT("lat")), Target->GetNumberField(TEXT("lng")), 0.15));
		Marker->SetActorScale3D(FVector(MarkerMetres, MarkerMetres, 0.3));
		Markers.Add(Marker);
	}
	Say(FString::Printf(TEXT("%s: %d targets"), *World->GetStringField(TEXT("name")), Markers.Num()));
}

// ----- Pictures -----

void ACompanion::ReadCameras(const TSharedPtr<FJsonObject>& Update)
{
	TSet<FString> Wanted;
	const TArray<TSharedPtr<FJsonValue>>* List = nullptr; // an older HARIS doesn't send it
	if (Update->TryGetArrayField(TEXT("cameras"), List))
	{
		for (const TSharedPtr<FJsonValue>& Value : *List)
		{
			const TSharedPtr<FJsonObject> Wish = Value->AsObject();
			const FString Agent = Wish->GetStringField(TEXT("agent"));
			Wanted.Add(Agent);
			TObjectPtr<ALiveCamera>& Live = Cameras.FindOrAdd(Agent);
			if (!Live)
			{
				Live = GetWorld()->SpawnActor<ALiveCamera>();
			}
			Live->Want(Wish->GetNumberField(TEXT("tilt")), Wish->GetIntegerField(TEXT("width")), Wish->GetIntegerField(TEXT("height")));
		}
	}
	for (auto It = Cameras.CreateIterator(); It; ++It)
	{
		if (!Wanted.Contains(It.Key()))
		{
			It.Value()->Destroy();
			It.RemoveCurrent();
		}
	}
}

void ACompanion::WorkCameras()
{
	for (const auto& [Agent, Live] : Cameras)
	{
		const TObjectPtr<AVehicle>* Vehicle = Vehicles.Find(Agent);
		if (!Vehicle)
		{
			continue;
		}
		Live->Work(*Vehicle, [this, &Agent, &Live](const FString& Body)
		{
			// 404 means that it is no longer wanted: the next update will say so too
			Ask(TEXT("POST"), TEXT("/companion/cameras/") + Agent, Body, [Eye = TWeakObjectPtr<ALiveCamera>(Live)](int32 Status, const TSharedPtr<FJsonObject>&)
			{
				if (Eye.IsValid())
				{
					Eye->Sent(Status == 200);
				}
			});
		});
	}
}

void ACompanion::DropCameras()
{
	for (const auto& [Agent, Live] : Cameras)
	{
		Live->Destroy();
	}
	Cameras.Empty();
}

void ACompanion::TakeScan(const TSharedPtr<FJsonObject>& Scan)
{
	const bool bHigh = Scan->GetStringField(TEXT("detail")) == TEXT("high");
	const int32 Width = bHigh ? 1920 : 240, Height = bHigh ? 1080 : 135;
	const FVector Eye = Place->Locate(Scan->GetNumberField(TEXT("lat")), Scan->GetNumberField(TEXT("lng")), Scan->GetNumberField(TEXT("height")));
	// Straight down, the top of the picture being the way the drone points
	const FRotator Down(-90, Scan->GetNumberField(TEXT("heading")) - 90, 0);

	UTextureRenderTarget2D* Film = NewObject<UTextureRenderTarget2D>(this);
	Film->InitCustomFormat(Width, Height, PF_B8G8R8A8, false);
	Camera->TextureTarget = Film;
	Camera->SetWorldLocationAndRotation(Eye, Down);
	Camera->HiddenActors.Empty();
	const FString Agent = Scan->GetStringField(TEXT("agent"));
	if (const TObjectPtr<AVehicle>* Own = Vehicles.Find(Agent))
	{
		Camera->HiddenActors.Add(Own->Get());
	}
	Camera->CaptureScene();
	TArray<FColor> Pixels;
	if (!Film->GameThread_GetRenderTargetResource()->ReadPixels(Pixels))
	{
		Say(TEXT("Couldn't read the picture back"), true); // HARIS shows the scenario's own image after 10 seconds
		return;
	}
	for (FColor& Pixel : Pixels)
	{
		Pixel.A = 255;
	}
	TArray64<uint8> Jpeg;
	FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), Width, Height), 90);

	// Where the target is in the picture, and how much of it nothing stands in front of
	const TSharedPtr<FJsonObject> At = Scan->GetObjectField(TEXT("targetAt"));
	const FVector Middle = Place->Locate(At->GetNumberField(TEXT("lat")), At->GetNumberField(TEXT("lng")), 0.3);
	const FTransform View(Down, Eye);
	const double Wide = FMath::Tan(FMath::DegreesToRadians(FieldOfView / 2.0)), Tall = Wide * Height / Width;
	double Left = 1, Top = 1, Right = 0, Bottom = 0;
	int32 Clear = 0;
	for (int32 I = 0; I < 9; ++I)
	{
		const FVector Point = Middle + FVector(I % 3 - 1, I / 3 - 1, 0) * MarkerMetres * 50;
		const FVector P = View.InverseTransformPosition(Point); // X ahead, Y right, Z up, as the camera has it
		if (P.X <= 1)
		{
			continue;
		}
		const double U = 0.5 + P.Y / P.X / Wide / 2, V = 0.5 - P.Z / P.X / Tall / 2;
		Left = FMath::Min(Left, U);
		Right = FMath::Max(Right, U);
		Top = FMath::Min(Top, V);
		Bottom = FMath::Max(Bottom, V);
		FHitResult Hit;
		if (U >= 0 && U <= 1 && V >= 0 && V <= 1 && !GetWorld()->LineTraceSingleByChannel(Hit, Eye, Point, ECC_Visibility))
		{
			++Clear;
		}
	}
	Left = FMath::Clamp(Left, 0.0, 1.0);
	Top = FMath::Clamp(Top, 0.0, 1.0);
	Right = FMath::Clamp(Right, 0.0, 1.0);
	Bottom = FMath::Clamp(Bottom, 0.0, 1.0);
	const FString Found = Clear == 0 ? FString() : FString::Printf(TEXT("{\"label\": \"marker\", \"score\": 1.0, \"box\": [%.5f, %.5f, %.5f, %.5f]}"), Left, Top, Right - Left, Bottom - Top);
	const FString Body = FString::Printf(TEXT("{\"visible\": %.3f, \"detections\": [%s], \"picture\": \""), Clear / 9.0, *Found) + FBase64::Encode(Jpeg.GetData(), static_cast<uint32>(Jpeg.Num())) + TEXT("\"}");
	const FString Id = Scan->GetStringField(TEXT("id"));
	Ask(TEXT("POST"), TEXT("/companion/scans/") + Id, Body, [this, Id](int32 Status, const TSharedPtr<FJsonObject>&)
	{
		if (Status != 200)
		{
			Say(FString::Printf(TEXT("HARIS didn't take scan %s (%d)"), *Id, Status), true);
		}
	});
}

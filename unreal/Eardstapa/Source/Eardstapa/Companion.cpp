#include "Companion.h"

#include "Misc/ScopeExit.h"

#include "Cockpit.h"
#include "Components/DirectionalLightComponent.h"
#include "Clock.h"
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
#include "GenericPlatform/GenericPlatformHttp.h"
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
#include "Mast.h"
#include "Panels.h"
#include "Misc/Paths.h"
#include "Place.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"
#include "Trails.h"
#include "Vehicle.h"
#include "Viewer.h"

DEFINE_LOG_CATEGORY_STATIC(LogHaris, Log, All);

namespace
{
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
	PrimaryActorTick.TickGroup = TG_PostPhysics; // after the vehicles have moved, for the viewer and the cameras
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
	Camera = CreateDefaultSubobject<USceneCaptureComponent2D>(TEXT("Camera"));
	Camera->SetupAttachment(RootComponent);
	Camera->bCaptureEveryFrame = false;
	Camera->bCaptureOnMovement = false;
	Camera->bAlwaysPersistRenderingState = true; // without it the engine leaves out the exposure and the rain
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
	bThermal = FParse::Param(FCommandLine::Get(), TEXT("Thermal"));
	int32 Pictures = 0;
	bAlone = FParse::Value(FCommandLine::Get(), TEXT("Dataset="), Pictures) && Pictures > 0;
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
	Sun = NewObject<UDirectionalLightComponent>(this);
	Sun->SetMobility(EComponentMobility::Movable);
	Sun->SetupAttachment(RootComponent);
	Sun->bAtmosphereSunLight = true;
	Sun->RegisterComponent();
	Moon = NewObject<UDirectionalLightComponent>(this);
	Moon->SetMobility(EComponentMobility::Movable);
	Moon->SetupAttachment(RootComponent);
	Moon->SetWorldRotation(FRotator(-50, -60, 0)); // always high in the south
	Moon->SetLightColor(FLinearColor(0.62f, 0.77f, 1));
	Moon->LightSourceAngle = 2.f;
	Moon->bAtmosphereSunLight = true;
	Moon->AtmosphereSunLightIndex = 1;
	Moon->SetVisibility(false);
	Moon->RegisterComponent();
	Air = NewObject<USkyAtmosphereComponent>(this);
	Air->SetupAttachment(RootComponent);
	Air->RegisterComponent();
	USkyLightComponent* Sky = NewObject<USkyLightComponent>(this);
	Sky->SetMobility(EComponentMobility::Movable);
	Sky->SetupAttachment(RootComponent);
	Sky->bRealTimeCapture = true;
	Sky->RegisterComponent();
	Haze = NewObject<UExponentialHeightFogComponent>(this);
	Haze->SetupAttachment(RootComponent);
	Haze->RegisterComponent();
	Eyes = NewObject<UPostProcessComponent>(this);
	Eyes->SetupAttachment(RootComponent);
	Eyes->bUnbound = true;
	OpenEyes(Eyes->Settings);
	Eyes->RegisterComponent();
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Rain.Rain"), nullptr, LOAD_NoWarn))
	{
		Rain = UMaterialInstanceDynamic::Create(Made, this);
	}
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Heat.Heat"), nullptr, LOAD_NoWarn))
	{
		Heat = UMaterialInstanceDynamic::Create(Made, this);
	}
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Sensor.Sensor"), nullptr, LOAD_NoWarn))
	{
		Sensor = UMaterialInstanceDynamic::Create(Made, this);
		Camera->PostProcessSettings.AddBlendable(Sensor, 1);
	}
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Clouds.Clouds"), nullptr, LOAD_NoWarn))
	{
		Clouds = UMaterialInstanceDynamic::Create(Made, this);
		Dome = NewObject<UStaticMeshComponent>(this);
		Dome->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Sphere.Sphere")));
		Dome->SetMaterial(0, Clouds);
		Dome->SetupAttachment(RootComponent);
		Dome->SetWorldScale3D(FVector(20000)); // 10 km around
		Dome->SetCastShadow(false);
		Dome->SetCollisionEnabled(ECollisionEnabled::NoCollision);
		Dome->SetVisibility(false);
		Dome->RegisterComponent();
	}
	SetWeather(nullptr, 0);
}

void ACompanion::SetWeather(const TSharedPtr<FJsonObject>& World, double Lat)
{
	double Hour = -1, Fog = 0, Wet = 0, Cloud = 0;
	const TSharedPtr<FJsonObject>* Conditions = nullptr; // an older HARIS, and most scenarios, don't send it
	if (World && World->TryGetObjectField(TEXT("conditions"), Conditions))
	{
		(*Conditions)->TryGetNumberField(TEXT("hour"), Hour);
		(*Conditions)->TryGetNumberField(TEXT("fog"), Fog);
		(*Conditions)->TryGetNumberField(TEXT("rain"), Wet);
		(*Conditions)->TryGetNumberField(TEXT("cloud"), Cloud);
	}
	Fog = FMath::Clamp(Fog, 0.0, 1.0);
	Wet = FMath::Clamp(Wet, 0.0, 1.0);
	Cloud = FMath::Clamp(Cloud, 0.0, 1.0);

	// Where the sun stands on 21 March or 23 September, by the sun's own clock (12 is when it is highest). Without an hour, a
	// little after noon
	FRotator Rays(-42, -60, 0);
	if (Hour >= 0)
	{
		const double Turned = FMath::DegreesToRadians((Hour - 12) * 15), North = FMath::DegreesToRadians(Lat);
		Rays = FVector(FMath::Sin(Turned), -FMath::Sin(North) * FMath::Cos(Turned), -FMath::Cos(North) * FMath::Cos(Turned)).Rotation();
	}
	const double Up = -Rays.Pitch; // degrees above the horizon
	// The moon comes up as the sun goes down, and gives just enough to fly by
	const double Night = FMath::Clamp((6 - Up) / 12, 0.0, 1.0);
	const double Day = FMath::Clamp(FMath::Pow(FMath::Max(0.0, (Up + 6) / 42), 1.2), 0.05, 1.0);
	Sun->SetVisibility(Up > -8);
	Sun->SetWorldRotation(Rays);
	Sun->SetIntensity(3 * (1 - 0.93 * Cloud));
	Moon->SetVisibility(Night > 0);
	Moon->SetIntensity(0.2 * Night * (1 - 0.93 * Cloud));
	Sun->SetLightSourceAngle(2 + 6 * Cloud); // wider than the real sun's 0.5: softer edges to the shadows, and more so through cloud
	// The sun here is far dimmer than the real one, to suit the exposure; without this the sky is that of dusk. It dims with the
	// sun, which cloud must not do twice
	Air->SetSkyLuminanceFactor(FLinearColor(3.6f, 3.1f, 2.5f) * static_cast<float>(1 / (1 - 0.93 * Cloud)));
	const FLinearColor Grey = FLinearColor(0.5f, 0.54f, 0.6f) * static_cast<float>(Day * (1 - 0.35 * Wet));
	if (Dome)
	{
		Dome->SetVisibility(Cloud > 0);
		Clouds->SetScalarParameterValue(TEXT("Amount"), Cloud);
		Clouds->SetVectorParameterValue(TEXT("Light"), Grey);
	}
	// Without fog, enough to pale the far side of the place and none between a low drone and the ground under it. With all of it,
	// things are lost from sight at some 60 m
	// A place 20 km across is there to see far
	const double Clear = 0.009 * FMath::Pow(100000 / FMath::Max(100000.0, Place ? Place->Reach() : 0), 0.8);
	Haze->SetFogDensity(Clear * FMath::Pow(1 / Clear, FMath::Pow(Fog, 0.8)));
	Haze->SetFogHeightFalloff(0.05f);
	Haze->SetStartDistance(Fog > 0 ? 0 : 8000);
	const float Thick = FMath::Min(1.0, 2 * FMath::Max(Fog, Cloud));
	Haze->SetSkyAtmosphereAmbientContributionColorScale(FLinearColor::White * (1 - Thick)); // the sky as it is behind the cloud
	Haze->SetFogInscatteringColor(FMath::Lerp(FLinearColor(0.16f, 0.2f, 0.25f) * static_cast<float>(Day), Grey * 0.6f, Thick));
	// Cameras open up in the dark, though not so far that night looks like day. The window is lighter than the scans, as the
	// same numbers come out darker there
	const float Bias = Heat && bThermal ? 0 : FMath::Clamp((12 - Up) / 18, 0.0, 1.0) * 1.8 + 0.3 * Cloud; // heat needs no light
	Camera->PostProcessSettings.AutoExposureBias = Bias;
	Dark = FMath::Clamp((12 - Up) / 18, 0.0, 1.0);
	SunWay = -Rays.Vector();
	const TSharedPtr<FJsonObject>* Block = nullptr;
	Optics = FOptics::Read(World && World->TryGetObjectField(TEXT("camera"), Block) ? Block : nullptr);
	Eyes->Settings.AutoExposureBias = 1.2f + Bias;
	Eyes->Settings.WeightedBlendables.Array.Empty();
	if (Rain && Wet > 0 && !(Heat && bThermal))
	{
		Rain->SetScalarParameterValue(TEXT("Amount"), Wet);
		Rain->SetVectorParameterValue(TEXT("Light"), FLinearColor(0.75f, 0.8f, 0.86f) * static_cast<float>(0.2 + 0.8 * FMath::Sqrt(Day)));
		Eyes->Settings.AddBlendable(Rain, 1); // it reaches the scans and the live cameras too
	}
	DayHeat = Up > 0 ? FMath::Min(Up / 40, 1.0) * (1 - 0.6 * Cloud) * (1 - 0.6 * Wet) : FMath::Max(Up / 25, -1.0); // below 0: how far into the night
	Fogginess = Fog;
	if (Heat)
	{
		Heat->SetScalarParameterValue(TEXT("Day"), DayHeat);
		Heat->SetVectorParameterValue(TEXT("Sun"), FLinearColor(-Rays.Vector()));
		Heat->SetScalarParameterValue(TEXT("Fog"), Fog);
		if (bThermal)
		{
			Eyes->Settings.AddBlendable(Heat, 1);
		}
	}
	if (Place)
	{
		Place->SetWet(FMath::Sqrt(Wet));
	}
	if (Conditions)
	{
		UE_LOG(LogHaris, Display, TEXT("Weather: hour %.1f (sun %.0f degrees up), fog %.2f, rain %.2f, cloud %.2f"), Hour, Up, Fog, Wet, Cloud);
	}
}

double ACompanion::ThroughFog(const FVector& From, const FVector& To) const
{
	// As the engine works it out (HeightFogCommon.ush)
	const double Length = FMath::Max(0.0, FVector::Dist(From, To) - Haze->StartDistance), Fall = Haze->FogHeightFalloff / 1000;
	const double Here = Haze->FogDensity / 1000 * FMath::Pow(2.0, -Fall * (From.Z - Haze->GetComponentLocation().Z)), Drop = Fall * (To.Z - From.Z);
	const double Mean = FMath::Abs(Drop) > 0.01 ? (1 - FMath::Pow(2.0, -Drop)) / Drop : FMath::Loge(2.0);
	return FMath::Pow(2.0, -Here * Mean * Length);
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
	if (bAlone)
	{
		return; // ADataset does the rest, without HARIS
	}
	if (AViewer* Viewer = Cast<AViewer>(UGameplayStatics::GetPlayerPawn(this, 0)))
	{
		Viewer->Look(DeltaSeconds, Vehicles, Place);
	}
	ShowHeat();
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
	AskAgain = Now + (Cameras.IsEmpty() ? NewsEvery : NewsEvery / 2); // somebody is turning a camera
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

	if (!Clock)
	{
		Clock = MakeShared<FClock>();
	}
	double Time = 0, Rate = 1;
	Update->TryGetNumberField(TEXT("time"), Time);
	Update->TryGetNumberField(TEXT("speed"), Rate);
	// A new time with something still where it was: a moment later the rest will be there too. If not, it did stop
	bool bHalf = false;
	for (const TSharedPtr<FJsonValue>& Value : Update->GetArrayField(TEXT("vehicles")))
	{
		const TSharedPtr<FJsonObject> V = Value->AsObject();
		const TObjectPtr<AVehicle>* Known = Vehicles.Find(V->GetStringField(TEXT("id")));
		bHalf |= Known && (*Known)->WouldStop(Place->Locate(V->GetNumberField(TEXT("lat")), V->GetNumberField(TEXT("lng")), 0), Time);
	}
	bDoubted = bHalf && !bDoubted;
	if (bDoubted)
	{
		ReadCameras(Update);
		return;
	}
	Clock->News(Time, Rate);
	TSet<FString> Seen;
	FString Pilots;
	for (const TSharedPtr<FJsonValue>& Value : Update->GetArrayField(TEXT("vehicles")))
	{
		const TSharedPtr<FJsonObject> V = Value->AsObject();
		const FString Id = V->GetStringField(TEXT("id"));
		Seen.Add(Id);
		TObjectPtr<AVehicle>& Vehicle = Vehicles.FindOrAdd(Id);
		if (!Vehicle)
		{
			Vehicle = GetWorld()->SpawnActor<AVehicle>();
		}
		FString Model; // only for the one that is flown by hand, and its wingmen
		bool bWingman = false;
		V->TryGetStringField(TEXT("model"), Model);
		V->TryGetBoolField(TEXT("wingman"), bWingman);
		bool bPiloted = false;
		V->TryGetBoolField(TEXT("piloted"), bPiloted);
		Pilots = bPiloted ? V->GetStringField(TEXT("id")) : Pilots;
		const FString Kind = V->GetStringField(TEXT("kind"));
		if (bPiloted && Kind != TEXT("air"))
		{
			Model = TEXT("driven");
		}
		Vehicle->Shape(Kind, Model);
		Vehicle->Stand(Place);
		Vehicle->SetWingman(bWingman);
		Vehicle->Keep(Clock);
		double Roll = 0;
		const bool bRoll = V->TryGetNumberField(TEXT("roll"), Roll);
		Vehicle->MoveTo(Place->Locate(V->GetNumberField(TEXT("lat")), V->GetNumberField(TEXT("lng")), V->GetNumberField(TEXT("height")), Vehicle->Kind() == FAttitude::Jet), V->GetNumberField(TEXT("heading")) - 90, V->GetNumberField(TEXT("height")), Time, bRoll ? TOptional<double>(Roll) : TOptional<double>());
	}
	Flown = Pilots;
	const TObjectPtr<AVehicle>* Leader = Vehicles.Find(Flown);
	for (const auto& [Id, Vehicle] : Vehicles)
	{
		Vehicle->Beside(Leader && Vehicle->IsWingman() ? Leader->Get() : nullptr);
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
	if (AViewer* Viewer = Cast<AViewer>(UGameplayStatics::GetPlayerPawn(this, 0)))
	{
		FString Follow; // likewise
		Update->TryGetStringField(TEXT("follow"), Follow);
		Viewer->Stay(Follow);
	}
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

	SetWeather(World, Lat);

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
		AActor* Marker = MakeMarker(bReal);
		Marker->SetActorLocation(Place->Locate(Target->GetNumberField(TEXT("lat")), Target->GetNumberField(TEXT("lng")), 0.15));
		Markers.Add(Marker);
	}
	if (Trails)
	{
		Trails->Destroy();
		Trails = nullptr;
	}
	const TArray<TSharedPtr<FJsonValue>>* Paths = nullptr; // only a recorded flight has them
	if (World->TryGetArrayField(TEXT("paths"), Paths) && !Paths->IsEmpty())
	{
		Trails = GetWorld()->SpawnActor<ATrails>();
		Trails->Draw(*Paths, *Place);
	}
	Say(FString::Printf(TEXT("%s: %d targets"), *World->GetStringField(TEXT("name")), Markers.Num()));
}

AActor* ACompanion::MakeMarker(bool bReal)
{
	AActor* Marker = GetWorld()->SpawnActor<AActor>();
	UStaticMeshComponent* Block = NewObject<UStaticMeshComponent>(Marker);
	Block->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Cube.Cube")));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Marker);
	Material->SetVectorParameterValue(TEXT("Color"), bReal ? FLinearColor(0.85f, 0.2f, 0.02f) : FLinearColor(0.3f, 0.3f, 0.3f));
	Block->SetMaterial(0, Material);
	Block->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Block->SetCustomDepthStencilValue(APlace::Target);
	Marker->SetRootComponent(Block);
	Block->RegisterComponent();
	Marker->SetActorScale3D(FVector(MarkerMetres, MarkerMetres, 0.3));
	return Marker;
}

// ----- Pictures -----

void ACompanion::ReadCameras(const TSharedPtr<FJsonObject>& Update)
{
	// Entries for the same view of the same vehicle, that differ only in the style of the picture, are feeds of one camera
	struct FView
	{
		FString Name; // the first entry's
		FString Agent;
		EView From = EView::Nose;
		FSeat::FTurn Turn;
		TArray<FWish> Wishes;
	};
	TArray<FView> Views;
	TMap<FString, double> Lit;
	bool bHub = false;
	const TArray<TSharedPtr<FJsonValue>>* List = nullptr; // an older HARIS doesn't send it, nor much of what is in it
	if (Update->TryGetArrayField(TEXT("cameras"), List))
	{
		for (const TSharedPtr<FJsonValue>& Value : *List)
		{
			const TSharedPtr<FJsonObject> Entry = Value->AsObject();
			FView View;
			View.Agent = Entry->GetStringField(TEXT("agent"));
			FString From, Mode;
			Entry->TryGetStringField(TEXT("view"), From);
			View.From = FSeat::Named(From);
			View.Turn.Tilt = Entry->GetNumberField(TEXT("tilt"));
			Entry->TryGetNumberField(TEXT("pan"), View.Turn.Pan);
			Entry->TryGetNumberField(TEXT("zoom"), View.Turn.Zoom);
			FWish Wish;
			Wish.Id = View.Agent;
			Entry->TryGetStringField(TEXT("id"), Wish.Id);
			Entry->TryGetStringField(TEXT("mode"), Mode);
			Wish.Style = Mode == TEXT("thermal-black") ? EStyle::ThermalBlack : Mode == TEXT("thermal") || bThermal ? EStyle::Thermal : Mode == TEXT("night") ? EStyle::Night : EStyle::Ordinary;
			Wish.Width = Entry->GetIntegerField(TEXT("width"));
			Wish.Height = Entry->GetIntegerField(TEXT("height"));
			Entry->TryGetNumberField(TEXT("quality"), Wish.Quality);
			Entry->TryGetNumberField(TEXT("rate"), Wish.Rate);
			View.Name = Wish.Id;
			bool bLight = false;
			Entry->TryGetBoolField(TEXT("light"), bLight);
			if (bLight)
			{
				Lit.Add(View.Agent, FMath::Clamp(View.Turn.Tilt, 35.0, 90.0)); // where the camera looks, but always downwards
			}
			const TSharedPtr<FJsonObject>* At = nullptr;
			if (Entry->TryGetObjectField(TEXT("at"), At)) // it is on no vehicle, but on a mast there
			{
				bHub = true;
				Aim.Empty();
				Entry->TryGetStringField(TEXT("aim"), Aim);
				if (!Mast)
				{
					Mast = GetWorld()->SpawnActor<AMast>();
				}
				const FVector Top = Place->Locate((*At)->GetNumberField(TEXT("lat")), (*At)->GetNumberField(TEXT("lng")), (*At)->GetNumberField(TEXT("height")));
				Mast->Stand(Top, *Place);
			}
			FView* Same = Views.FindByPredicate([&View](const FView& One)
			{
				return One.Agent == View.Agent && One.From == View.From && FMath::IsNearlyEqual(One.Turn.Tilt, View.Turn.Tilt, 0.01) && FMath::IsNearlyEqual(One.Turn.Pan, View.Turn.Pan, 0.01) && FMath::IsNearlyEqual(One.Turn.Zoom, View.Turn.Zoom, 0.001);
			});
			if (!Same)
			{
				Same = &Views.Add_GetRef(View);
			}
			Same->Wishes.Add(Wish);
		}
	}
	TSet<FString> Wanted;
	int32 SmallOnes = 0;
	for (FView& View : Views)
	{
		// The larger picture first: it is the main one, whatever the order in which they were asked for
		View.Wishes.StableSort([](const FWish& One, const FWish& Other) { return One.Width > Other.Width; });
		View.Name = View.Wishes[0].Id;
		SmallOnes += View.Wishes[0].Width <= 640;
	}
	for (const FView& View : Views)
	{
		Wanted.Add(View.Name);
		TObjectPtr<ALiveCamera>& Live = Cameras.FindOrAdd(View.Name);
		if (!Live)
		{
			Live = GetWorld()->SpawnActor<ALiveCamera>();
		}
		Live->Fit(Optics, Sensor ? Sensor->Parent : nullptr);
		Live->Expose(Camera->PostProcessSettings.AutoExposureBias, Dark);
		Live->Warm(DayHeat, Fogginess, SunWay);
		Live->Want(View.From, View.Turn, View.Wishes, FMath::Clamp(24.0 / FMath::Max(1, SmallOnes), 5.0, 10.0));
		OnWhat.Add(View.Name, View.Agent);
	}
	for (const auto& [Id, Vehicle] : Vehicles)
	{
		Vehicle->SetSearchlight(Lit.FindRef(Id));
		if (Vehicle->IsNight() != Dark > 0.5)
		{
			Vehicle->SetNight(Dark > 0.5);
		}
	}
	for (auto It = Cameras.CreateIterator(); It; ++It)
	{
		if (!Wanted.Contains(It.Key()))
		{
			OnWhat.Remove(It.Key());
			It.Value()->Destroy();
			It.RemoveCurrent();
		}
	}
	bMastUsed = bHub;
}

void ACompanion::WorkCameras()
{
	if (Mast && bMastUsed)
	{
		const TObjectPtr<AVehicle>* Target = Vehicles.Find(Aim);
		const FVector At = Target ? (*Target)->GetActorLocation() : FVector::ZeroVector;
		Mast->Turn(Target ? &At : nullptr, GetWorld()->GetDeltaSeconds());
	}
	// The one that has waited longest goes first, so that with more cameras than there is room for all of them get slower
	// alike. A large picture may push in a little
	const auto Turn = [](const ALiveCamera& One) { return One.Due() - (One.IsSmall() ? 0 : 0.03); };
	Cameras.ValueStableSort([&Turn](const ALiveCamera& One, const ALiveCamera& Other) { return Turn(One) < Turn(Other); });
	// From whichever thread made the picture, and not from here, where it would have to wait for the next frame
	const auto Send = [Address = Haris + TEXT("/companion/cameras/"), Mine = Token](const TSharedPtr<FFeed, ESPMode::ThreadSafe>& Feed, const FString& Id, const FString& Body)
	{
		const TSharedRef<IHttpRequest, ESPMode::ThreadSafe> Request = FHttpModule::Get().CreateRequest();
		Request->SetURL(Address + FGenericPlatformHttp::UrlEncode(Id));
		Request->SetVerb(TEXT("POST"));
		Request->SetHeader(TEXT("X-Companion"), TEXT("1"));
		Request->SetHeader(TEXT("X-Companion-Token"), Mine);
		Request->SetHeader(TEXT("Content-Type"), TEXT("application/json"));
		Request->SetTimeout(10);
		Request->SetContentAsString(Body);
		Request->SetDelegateThreadPolicy(EHttpRequestDelegateThreadPolicy::CompleteOnHttpThread);
		// 404 means that it is no longer wanted: the next update will say so too
		Request->OnProcessRequestComplete().BindLambda([Feed](FHttpRequestPtr, FHttpResponsePtr Response, bool bWorked)
		{
			--Feed->Flying;
			Feed->Taken += bWorked && Response.IsValid() && Response->GetResponseCode() == 200;
		});
		Request->ProcessRequest();
	};
	int32 Room = GetWorld()->GetDeltaSeconds() > 1 / 45.0 ? 3 : 1; // more would make the window stutter
	for (const auto& [Name, Live] : Cameras)
	{
		const FString Agent = OnWhat.FindRef(Name);
		const TObjectPtr<AVehicle>* Vehicle = Vehicles.Find(Agent);
		const AMast* From = !Vehicle && bMastUsed && Agent == TEXT("HUB") ? Mast.Get() : nullptr;
		if ((!Vehicle && !From) || !Place)
		{
			continue;
		}
		Live->Work(Vehicle ? Vehicle->Get() : nullptr, From, Vehicles, *Place, Room, Send);
	}
}

TArray<FPane> ACompanion::Panes() const
{
	TArray<FPane> All;
	for (const auto& [Name, Live] : Cameras)
	{
		const FString Agent = OnWhat.FindRef(Name);
		const TObjectPtr<AVehicle>* On = Vehicles.Find(Agent);
		Live->Show(Agent, On && (*On)->IsCrewed(), All);
	}
	All.Sort([](const FPane& One, const FPane& Other) { return One.Id < Other.Id; });
	return All;
}

void ACompanion::Inquire(bool bSeen)
{
	const double Now = FPlatformTime::Seconds();
	if (!bSeen || Token.IsEmpty() || Now < InquireAgain)
	{
		return;
	}
	InquireAgain = Now + 1;
	Ask(TEXT("GET"), TEXT("/companion/hub"), FString(), [this](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		const TArray<TSharedPtr<FJsonValue>>* List = nullptr;
		if (Status != 200 || !Body.IsValid() || !Body->TryGetArrayField(TEXT("vehicles"), List))
		{
			InquireAgain = FPlatformTime::Seconds() + 30; // an older HARIS doesn't have it
			return;
		}
		Figures.Empty();
		for (const TSharedPtr<FJsonValue>& Value : *List)
		{
			const TSharedPtr<FJsonObject> One = Value->AsObject();
			FKnown& Is = Figures.Add(One->GetStringField(TEXT("id")));
			One->TryGetNumberField(TEXT("battery"), Is.Battery);
			One->TryGetNumberField(TEXT("distance"), Is.Distance);
			One->TryGetNumberField(TEXT("link"), Is.Link);
		}
	});
}

void ACompanion::ShowHeat()
{
	bool bWanted = bThermal;
	for (const auto& [Agent, Live] : Cameras)
	{
		bWanted |= Live->IsThermal();
	}
	if (!Heat || (!bWanted && !bHeatShown))
	{
		return;
	}
	// The kinds of things are drawn once more, only while a thermal camera is on. New things come at any time, so all are asked
	auto Show = [bWanted](AActor* Thing)
	{
		if (Thing)
		{
			Thing->ForEachComponent<UPrimitiveComponent>(false, [bWanted](UPrimitiveComponent* Component)
			{
				if (Component->CustomDepthStencilValue > 0)
				{
					Component->SetRenderCustomDepth(bWanted); // does nothing if it is so already
				}
			});
		}
	};
	Show(Place);
	for (const auto& [Id, Vehicle] : Vehicles)
	{
		Show(Vehicle);
	}
	for (AActor* Marker : Markers)
	{
		Show(Marker);
	}
	Show(Mast);
	bHeatShown = bWanted;
}

void ACompanion::DropCameras()
{
	for (const auto& [Agent, Live] : Cameras)
	{
		Live->Destroy();
	}
	Cameras.Empty();
	OnWhat.Empty();
}

bool ACompanion::Photograph(const FVector& Eye, const FRotator& Way, AActor* Own, const FVector& Going, double Turning, int32 Width, int32 Height, float Seed, TArray<FColor>& Pixels)
{
	if (!Film || Film->SizeX != Width || Film->SizeY != Height)
	{
		Film = NewObject<UTextureRenderTarget2D>(this);
		Film->InitCustomFormat(Width, Height, PF_B8G8R8A8, false);
	}
	Camera->TextureTarget = Film;
	Camera->SetWorldLocationAndRotation(Eye, Way);
	Camera->HiddenActors.Empty();
	ACockpit::HideAll(GetWorld(), Camera->HiddenActors);
	if (Own)
	{
		Camera->HiddenActors.Add(Own);
	}
	if (Sensor)
	{
		Optics.Put(Sensor, { Way, Going, FVector(0, 0, Turning), Dark, FieldOfView, static_cast<double>(Width) / Height, 0, Seed, bThermal ? EStyle::Thermal : EStyle::Ordinary });
	}
	Camera->bCameraCutThisFrame = true; // nothing of the picture before
	Camera->CaptureScene();
	if (!Film->GameThread_GetRenderTargetResource()->ReadPixels(Pixels))
	{
		Say(TEXT("Couldn't read the picture back"), true);
		return false;
	}
	for (FColor& Pixel : Pixels)
	{
		Pixel.A = 255;
	}
	return true;
}

void ACompanion::TakeScan(const TSharedPtr<FJsonObject>& Scan)
{
	const bool bHigh = Scan->GetStringField(TEXT("detail")) == TEXT("high");
	const int32 Width = bHigh ? 1920 : 240, Height = bHigh ? 1080 : 135;
	const FVector Eye = Place->Locate(Scan->GetNumberField(TEXT("lat")), Scan->GetNumberField(TEXT("lng")), Scan->GetNumberField(TEXT("height")));
	// Straight down, the top of the picture being the way the drone points
	const FRotator Down(-90, Scan->GetNumberField(TEXT("heading")) - 90, 0);
	TArray<FColor> Pixels;
	const TObjectPtr<AVehicle>* Own = Vehicles.Find(Scan->GetStringField(TEXT("agent")));
	// HARIS keeps this one, so everybody has to be where HARIS has them, also somebody who is shown ahead of that
	for (const auto& [Other, Vehicle] : Vehicles)
	{
		const FVector Shown = Vehicle->GetActorLocation();
		Vehicle->Truly(true);
		if (Other == Flown || Vehicle->IsWingman())
		{
			UE_LOG(LogHaris, Verbose, TEXT("For scan %s, %s is put back %.2f m to where HARIS has it"), *Scan->GetStringField(TEXT("id")), *Other, FVector::Dist(Shown, Vehicle->GetActorLocation()) / 100);
		}
	}
	ON_SCOPE_EXIT
	{
		for (const auto& [Other, Vehicle] : Vehicles)
		{
			Vehicle->Truly(false);
		}
	};
	if (!Photograph(Eye, Down, Own ? Own->Get() : nullptr, Own ? (*Own)->Going() : FVector::ZeroVector, Own ? (*Own)->Swinging() : 0, Width, Height, FMath::FRand() * 6000, Pixels))
	{
		return; // HARIS shows the scenario's own image after 10 seconds
	}
	TArray64<uint8> Jpeg;
	FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), Width, Height), 90);

	// Where the target is in the picture, and how much of it nothing stands in front of: walls, roofs and trees, leaf by leaf
	constexpr int32 Across = 15;
	const TSharedPtr<FJsonObject> At = Scan->GetObjectField(TEXT("targetAt"));
	const FVector Middle = Place->Locate(At->GetNumberField(TEXT("lat")), At->GetNumberField(TEXT("lng")), 0.3);
	const FTransform View(Down, Eye);
	const double Wide = FMath::Tan(FMath::DegreesToRadians(FieldOfView / 2.0)), Tall = Wide * Height / Width;
	double Left = 1, Top = 1, Right = 0, Bottom = 0;
	int32 Clear = 0;
	FCollisionQueryParams Look;
	Look.bTraceComplex = true;
	for (int32 I = 0; I < Across * Across; ++I)
	{
		const FVector Point = Middle + FVector(2.0 * (I % Across) / (Across - 1) - 1, 2.0 * (I / Across) / (Across - 1) - 1, 0) * MarkerMetres * 50;
		const FVector P = View.InverseTransformPosition(Point); // X ahead, Y right, Z up, as the camera has it
		if (P.X <= 1)
		{
			continue;
		}
		const FVector2D Seen = Optics.Through(FVector2D(0.5 + P.Y / P.X / Wide / 2, 0.5 - P.Z / P.X / Tall / 2), Wide / Tall);
		const double U = Seen.X, V = Seen.Y;
		Left = FMath::Min(Left, U);
		Right = FMath::Max(Right, U);
		Top = FMath::Min(Top, V);
		Bottom = FMath::Max(Bottom, V);
		FHitResult Hit;
		if (U >= 0 && U <= 1 && V >= 0 && V <= 1 && !GetWorld()->LineTraceSingleByChannel(Hit, Eye, Point, ECC_Visibility, Look))
		{
			++Clear;
		}
	}
	Left = FMath::Clamp(Left, 0.0, 1.0);
	Top = FMath::Clamp(Top, 0.0, 1.0);
	Right = FMath::Clamp(Right, 0.0, 1.0);
	Bottom = FMath::Clamp(Bottom, 0.0, 1.0);
	const FString Found = Clear == 0 ? FString() : FString::Printf(TEXT("{\"label\": \"marker\", \"score\": 1.0, \"box\": [%.5f, %.5f, %.5f, %.5f]}"), Left, Top, Right - Left, Bottom - Top);
	const FString Body = FString::Printf(TEXT("{\"visible\": %.3f, \"through_fog\": %.3f, \"detections\": [%s], \"picture\": \""), static_cast<double>(Clear) / (Across * Across), ThroughFog(Eye, Middle), *Found) + FBase64::Encode(Jpeg.GetData(), static_cast<uint32>(Jpeg.Num())) + TEXT("\"}");
	const FString Id = Scan->GetStringField(TEXT("id"));
	Ask(TEXT("POST"), TEXT("/companion/scans/") + Id, Body, [this, Id](int32 Status, const TSharedPtr<FJsonObject>&)
	{
		if (Status != 200)
		{
			Say(FString::Printf(TEXT("HARIS didn't take scan %s (%d)"), *Id, Status), true);
		}
	});
}

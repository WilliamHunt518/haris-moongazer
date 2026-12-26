#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Interfaces/IHttpRequest.h"
#include "Optics.h"
#include "Companion.generated.h"

struct FPane;
class ALiveCamera;
class AMast;
class APlace;
class FClock;
class ATrails;
class AVehicle;
class FJsonObject;
class UDirectionalLightComponent;
class UExponentialHeightFogComponent;
class UMaterialInstanceDynamic;
class UPostProcessComponent;
class USceneCaptureComponent2D;
class USkyAtmosphereComponent;
class UStaticMeshComponent;
class UTextureRenderTarget2D;

/**
 * Connects to HARIS (docs/companion.md), shows where every vehicle is, answers each scan with a picture, and sends the
 * view from a drone that is flown by hand.
 * Command line: -Haris=http://localhost:44101 and -Places=<folder made by make_world.py, one folder per place>.
 * -Thermal makes the window and every picture that of a thermal camera.
 */
UCLASS()
class ACompanion : public AActor
{
	GENERATED_BODY()

	friend class ADataset; // which takes pictures with the same place, light and camera

public:
	static constexpr float FieldOfView = 70;   // degrees, across: as in tools/world/test_companion.py
	static constexpr double MarkerMetres = 2;  // a target is a plain block until it is decided what targets look like

	ACompanion();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

	/** For the panels of the window: the pictures that HARIS wants now, always in the same order, and what is known. */
	TArray<FPane> Panes() const;
	const TMap<FString, TObjectPtr<AVehicle>>& Everybody() const { return Vehicles; }
	const APlace* Where() const { return Place; }
	FString AimedAt() const { return bMastUsed ? Aim : FString(); }
	FString Pilot() const { return Flown; }
	struct FKnown { double Battery = 0, Distance = 0, Link = 1; };
	const FKnown* Known(const FString& Id) const { return Figures.Find(Id); }
	/** Every frame: whether somebody sees those, which HARIS has to be asked for. */
	void Inquire(bool bSeen);

	/** Asks HARIS something; the answer comes in a later frame, with status 0 when there was none. */
	using FAnswer = TFunction<void(int32 Status, const TSharedPtr<FJsonObject>& Body)>;

	void Ask(const FString& Verb, const FString& Path, const FString& Body, FAnswer Answer);

private:
	void Connect();
	void ReadWorld(const TSharedPtr<FJsonObject>& World);
	AActor* MakeMarker(bool bReal);
	void ReadUpdate(const TSharedPtr<FJsonObject>& Update);
	void ReadCameras(const TSharedPtr<FJsonObject>& Update);
	void WorkCameras();
	void DropCameras();
	/** From this place and way, as the camera of a drone that is Going and Turning so (cm/s, degrees/s) has it. Own isn't in it. */
	bool Photograph(const FVector& Eye, const FRotator& Way, AActor* Own, const FVector& Going, double Turning, int32 Width, int32 Height, float Seed, TArray<FColor>& Pixels);
	void TakeScan(const TSharedPtr<FJsonObject>& Scan);
	void MakeLight();
	void SetWeather(const TSharedPtr<FJsonObject>& World, double Lat);
	double ThroughFog(const FVector& From, const FVector& To) const;
	void ShowHeat();
	void Wait(const FString& Why);
	void Say(const FString& Text, bool bWrong = false) const;

	UPROPERTY()
	TObjectPtr<USceneCaptureComponent2D> Camera;
	UPROPERTY()
	TObjectPtr<APlace> Place;
	UPROPERTY()
	TMap<FString, TObjectPtr<AVehicle>> Vehicles;
	UPROPERTY()
	TMap<FString, TObjectPtr<ALiveCamera>> Cameras; // by the id of their main feed
	TMap<FString, FString> OnWhat;                  // which vehicle each is on
	UPROPERTY()
	TObjectPtr<AMast> Mast;                         // at the hub, once somebody has looked from it
	FString Aim;                                    // the vehicle that its camera is to look at, or nothing
	bool bMastUsed = false;
	FString Flown;                                  // the vehicle that somebody flies by hand
	TMap<FString, FKnown> Figures;
	double InquireAgain = 0;
	UPROPERTY()
	TArray<TObjectPtr<AActor>> Markers;
	UPROPERTY()
	TObjectPtr<ATrails> Trails;

	UPROPERTY()
	TObjectPtr<UDirectionalLightComponent> Sun;
	UPROPERTY()
	TObjectPtr<UDirectionalLightComponent> Moon;
	UPROPERTY()
	TObjectPtr<USkyAtmosphereComponent> Air;
	UPROPERTY()
	TObjectPtr<UExponentialHeightFogComponent> Haze;
	UPROPERTY()
	TObjectPtr<UPostProcessComponent> Eyes;
	UPROPERTY()
	TObjectPtr<UStaticMeshComponent> Dome;
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Clouds;
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Rain;
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Heat; // the picture of a thermal camera
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Sensor; // the faults of a real one
	UPROPERTY()
	TObjectPtr<UTextureRenderTarget2D> Film;     // of the last scan

	bool bDoubted = false;         // the last news were left aside, as they seemed to be only half ready
	TSharedPtr<FClock> Clock;      // which moment of the mission is shown
	FOptics Optics;
	double Dark = 0;        // from 0 by day to 1 at night
	double DayHeat = 1;     // how far the day has warmed things, for a thermal picture
	double Fogginess = 0;
	FVector SunWay = FVector::UpVector; // the way to it

	FString Haris;
	FString Places;
	FString Token;
	FString PlaceName;
	bool bThermal = false;  // every picture, not only those of the cameras that HARIS wants so
	bool bHeatShown = false;
	bool bAlone = false;    // no HARIS: a set of pictures is being made
	int32 Mission = -1;
	int32 TargetCount = -1;
	bool bAsking = false;   // one request for news at a time
	double AskAgain = 0;    // seconds of real time
	TSet<FString> Done;     // scans already answered in this mission
};

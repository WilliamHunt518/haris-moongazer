#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Interfaces/IHttpRequest.h"
#include "Companion.generated.h"

class ALiveCamera;
class APlace;
class AVehicle;
class FJsonObject;
class UDirectionalLightComponent;
class UExponentialHeightFogComponent;
class UMaterialInstanceDynamic;
class UPostProcessComponent;
class USceneCaptureComponent2D;
class USkyAtmosphereComponent;
class UStaticMeshComponent;

/**
 * Connects to HARIS (docs/companion.md), shows where every vehicle is, answers each scan with a picture, and sends the
 * view from a drone that is flown by hand.
 * Command line: -Haris=http://localhost:44101, -Places=<folder made by make_world.py, one folder per place> and
 * -Follow=UAV-1 to look at that vehicle from behind, -Distance=15 metres away.
 * -Thermal makes the window and every picture that of a thermal camera.
 */
UCLASS()
class ACompanion : public AActor
{
	GENERATED_BODY()

public:
	ACompanion();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

private:
	using FAnswer = TFunction<void(int32 Status, const TSharedPtr<FJsonObject>& Body)>;

	void Ask(const FString& Verb, const FString& Path, const FString& Body, FAnswer Answer);
	void Connect();
	void ReadWorld(const TSharedPtr<FJsonObject>& World);
	void ReadUpdate(const TSharedPtr<FJsonObject>& Update);
	void ReadCameras(const TSharedPtr<FJsonObject>& Update);
	void WorkCameras();
	void DropCameras();
	void TakeScan(const TSharedPtr<FJsonObject>& Scan);
	void MakeLight();
	void SetWeather(const TSharedPtr<FJsonObject>& World, double Lat);
	double ThroughFog(const FVector& From, const FVector& To) const;
	void ShowHeat();
	void Chase();
	void Wait(const FString& Why);
	void Say(const FString& Text, bool bWrong = false) const;

	UPROPERTY()
	TObjectPtr<USceneCaptureComponent2D> Camera;
	UPROPERTY()
	TObjectPtr<APlace> Place;
	UPROPERTY()
	TMap<FString, TObjectPtr<AVehicle>> Vehicles;
	UPROPERTY()
	TMap<FString, TObjectPtr<ALiveCamera>> Cameras; // by the drone they are on
	UPROPERTY()
	TArray<TObjectPtr<AActor>> Markers;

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

	FString Haris;
	FString Places;
	FString Follow;
	float Distance = 15;    // metres to the vehicle that is followed
	FString Token;
	FString PlaceName;
	bool bThermal = false;  // every picture, not only those of the cameras that HARIS wants so
	bool bHeatShown = false;
	int32 Mission = -1;
	int32 TargetCount = -1;
	bool bAsking = false;   // one request for news at a time
	double AskAgain = 0;    // seconds of real time
	TSet<FString> Done;     // scans already answered in this mission
};

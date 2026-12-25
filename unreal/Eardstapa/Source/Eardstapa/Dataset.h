#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Dataset.generated.h"

class ACompanion;
class FJsonObject;
class FJsonValue;

/**
 * Labelled pictures for training and testing detectors, made without HARIS: orange target blocks on open ground, at the
 * edge of trees and beside buildings, seen from a drone somewhere above them. unreal/README.md has what is written.
 * Command line: -Dataset=500 (how many) -DatasetOut=<folder> -DatasetSeed=1 -DatasetPlace=Common -DatasetWidth=1280
 * -DatasetHeight=720, and -DatasetWeather for a random hour, fog, rain and cloud; or -Hour= -Fog= -Rain= -Cloud=.
 */
UCLASS()
class ADataset : public AActor
{
	GENERATED_BODY()

public:
	ADataset();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;

	UPROPERTY()
	TObjectPtr<ACompanion> With; // whose place, light and camera these are

private:
	struct FBlock
	{
		FTransform At;     // the middle of its underside, Z up from the ground
		FString Where;     // open, trees or building
	};

	bool Begin();
	void NewWeather();
	bool Hang(FVector& Eye, FRotator& Way);
	void Scatter(const FVector& Eye, const FRotator& Way);
	bool Lay(const FVector2D& Near, const FString& Where, FBlock& Block);
	void Take();
	bool Hidden(const FVector& From, const FVector& To) const;
	void Finish();
	void Stop(const FString& Why);

	FRandomStream Chance;
	FString Out, PlaceName;
	int32 Wanted = 0, Taken = 0, Width = 1280, Height = 720, Seed = 1;
	bool bWeather = false, bBegun = false, bOver = false;
	int32 Trials = 5;     // pictures thrown away at the start: things that were never drawn before are missing in the first
	int32 Wait = 0;       // frames, for the light to settle
	double Started = 0, Ready = 0; // seconds of real time
	double Lat = 0;
	TSharedPtr<FJsonObject> World;
	TArray<FBlock> Blocks;
	TArray<TSharedPtr<FJsonValue>> Images, Notes; // of the whole set
	TArray<TFuture<bool>> Writing;
};

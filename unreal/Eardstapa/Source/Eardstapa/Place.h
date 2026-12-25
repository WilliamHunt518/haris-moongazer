#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Place.generated.h"

class UInstancedStaticMeshComponent;
class UMaterialInstanceDynamic;
class UMaterialInterface;
class UProceduralMeshComponent;
class UStaticMesh;

/**
 * The ground, roads, water, buildings and trees, built from the place.bin that tools/world/make_world.py makes.
 *
 * Unreal's axes here: X east, Y south, Z up, in centimetres from the centre of the place. A heading, clockwise from
 * north, is a yaw of heading - 90.
 */
UCLASS()
class APlace : public AActor
{
	GENERATED_BODY()

public:
	APlace();

	/** Builds the place, or returns false with the reason. */
	bool Load(const FString& File, FString& Why);

	/** Without a place.bin: a flat green square around this point. */
	void MakeFlat(double Lat, double Lng);

	/** Where something is that flies Height metres above the ground at Lat, Lng. */
	FVector Locate(double Lat, double Lng, double Height) const;

	/** The other way round: the latitude, longitude and metres above the ground of a point. */
	void Whereabouts(const FVector& At, double& Lat, double& Lng, double& Height) const;

	/** How wet the ground, roads and buildings look, from 0 to 1. */
	void SetWet(float Wet);

	/** Lets the hills shade what is behind them, if this sun (the way to it) is low enough for that. */
	void SetSun(const FVector& To);

	/** The kinds of thing the thermal camera tells apart (HEAT in Tools/make_look.py). Everything without one is sky. */
	enum EKind { Ground = 1, Road, Track, Water, Wall, Roof, Leaves, Vehicle, Target };

	/** Height of the ground in centimetres, on the triangles it is drawn with. */
	double GroundAt(double X, double Y) const;

private:
	/** From Content/Look, which Tools/make_look.py makes; without it, the engine's plain material in this colour. */
	UMaterialInterface* Look(const FString& Name, const FLinearColor& Colour);
	UMaterialInterface* Coloured(const FLinearColor& Colour);
	UInstancedStaticMeshComponent* Instances(UStaticMesh* Shape, bool bBlocksView);
	UProceduralMeshComponent* Part(const FString& What);

	UPROPERTY()
	TObjectPtr<UProceduralMeshComponent> Mesh; // the ground

	UPROPERTY()
	TMap<FString, TObjectPtr<UProceduralMeshComponent>> Parts; // and the rest, each kind by itself

	/** The hills again, coarser and a little lower, only for their shadow: that of the real ground costs too much. */
	UPROPERTY()
	TObjectPtr<UProceduralMeshComponent> Hills;

	UPROPERTY()
	TArray<TObjectPtr<UMaterialInstanceDynamic>> CanBeWet;

	double CentreLat = 0;
	double CentreLng = 0;
	int32 Posts = 0;       // along a side of the ground
	float Step = 0;        // centimetres between them
	float Highest = 0;
	float Edge = 0;        // X and Y of the first one, in the north-west corner
	TArray<float> Heights; // row by row, to the south
};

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

	/** Where something is that flies Height metres above the ground at Lat, Lng. HARIS keeps a jet at its height above whatever is
	    under it; bFast is for one, and evens out the hills, which it would jump over otherwise. */
	FVector Locate(double Lat, double Lng, double Height, bool bFast = false) const;
	/** The same for a point that is known in centimetres. */
	FVector Raise(double X, double Y, double Height, bool bFast) const;

	/** The other way round: the latitude, longitude and metres above the ground of a point. */
	void Whereabouts(const FVector& At, double& Lat, double& Lng, double& Height) const;

	/** How wet the ground, roads and buildings look, from 0 to 1. */
	void SetWet(float Wet);

	/** The kinds of thing the thermal camera tells apart (HEAT in Tools/make_look.py). Everything without one is sky. */
	enum EKind { Ground = 1, Road, Track, Water, Wall, Roof, Leaves, Vehicle, Target, Skin, Exhaust, Plume };

	/** Height of the ground in centimetres, on the triangles it is drawn with. */
	double GroundAt(double X, double Y) const;

	/** For ADataset: how far the place goes from its centre to each side, how much wood there is at a point (0 to 1), whether
	    water or a building is there, and whether the buildings can be hit by a line yet. */
	double Reach() const { return -Edge; }
	double WoodAt(double X, double Y) const;
	bool IsCovered(double X, double Y) const;
	bool IsReady() const;

	/** Trunks, with the radius of the crown as Z, and corners of walls. */
	TArray<FVector> Trees, Walls;
	TArray<float> Tops; // how high each of the trees reaches
	const FVector* Nearest(const TArray<FVector>& Of, const FVector2D& To) const;

private:
	/** The land beyond the edge, so that one can leave the place: it goes over into a plain in the place's average colour. */
	void Beyond();
	void Cover(const TArray<FVector>& Vertices, const TArray<int32>& Corners);

	/** From Content/Look, which Tools/make_look.py makes; without it, the engine's plain material in this colour. */
	UMaterialInterface* Look(const FString& Name, const FLinearColor& Colour);
	UMaterialInterface* Coloured(const FLinearColor& Colour);
	UInstancedStaticMeshComponent* Instances(UStaticMesh* Shape, bool bBlocksView);
	UProceduralMeshComponent* Part(const FString& What);

	UPROPERTY()
	TObjectPtr<UProceduralMeshComponent> Mesh; // the ground

	UPROPERTY()
	TMap<FString, TObjectPtr<UProceduralMeshComponent>> Parts; // and the rest, each kind by itself

	UPROPERTY()
	TArray<TObjectPtr<UMaterialInstanceDynamic>> CanBeWet;

	double Outland = 0;    // the height of the land far outside
	double CentreLat = 0;
	double CentreLng = 0;
	int32 Posts = 0;       // along a side of the ground
	float Step = 0;        // centimetres between them
	float Edge = 0;        // X and Y of the first one, in the north-west corner
	TArray<float> Heights; // row by row, to the south
	TArray<float> Wood;    // likewise
	TBitArray<> Covered;   // by water or a building, for each square of Grain centimetres
	double Grain = 100;
};

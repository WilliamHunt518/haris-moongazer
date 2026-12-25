#pragma once

#include "CoreMinimal.h"

class AVehicle;
class APlace;
class UMaterialInstanceDynamic;
class UProceduralMeshComponent;
class UStaticMeshComponent;

/**
 * A crewed light helicopter, 12 m long with its rotor, for the vehicle that somebody flies by hand when the scenario says so.
 * All in metres from the middle of its cabin, where HARIS has the vehicle; X is forwards, Y to the right. There is nobody in it.
 */
namespace Helicopter
{
	/** What turns, and how fast beside the main rotor; each about its own upward axis. */
	struct FTurning
	{
		TArray<TObjectPtr<USceneComponent>> Parts;
		TArray<double> Fast;
	};

	/** The whole of it from outside. Lights are those for the night. */
	void Outside(USceneComponent* Under, FTurning& Turning, TArray<TObjectPtr<USceneComponent>>& Lights);

	/** What its pilot sees of it, round the eye, which is the middle of Under. */
	void Inside(USceneComponent* Under, FTurning& Turning);

	/** Where the pilot's eye is: on the right, as in most helicopters. */
	inline const FVector Eye(1.1, 0.42, 0.4);

	/** Its camera, under the nose. */
	inline const FVector Camera(2.1, 0, -1);
}

/** The panel before a pilot or driver: speed, height (when it flies) and heading, as dials with figures, and a map with the wingmen. */
class FInstruments
{
public:
	/** At is its middle, in metres. The speed dial goes once round at Full metres a second. */
	void Build(USceneComponent* Under, const FVector& At, bool bFlies, double Full);

	/** Every frame. Dark is from 0 by day to 1 at night. */
	void Show(const AVehicle& Own, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, double Dark);

private:
	struct FDial
	{
		USceneComponent* Needle = nullptr;
		TArray<UStaticMeshComponent*> Bars; // seven for each of the three figures
	};
	USceneComponent* Dial(const FVector2D& At, double Wide, FDial& Dial, int32 Ticks);
	UStaticMeshComponent* Mark(USceneComponent* Under, const TCHAR* Shape, const FVector& At, const FVector& Metres, UMaterialInstanceDynamic* Colour, const FRotator& Turn = FRotator::ZeroRotator);
	static void Write(FDial& Dial, int32 Number);

	// All of them belong to the cockpit, and go when it goes
	USceneComponent* Panel = nullptr;
	FDial Speed, Height, Heading;
	USceneComponent* Map = nullptr;
	TArray<UStaticMeshComponent*> Blips;
	UMaterialInstanceDynamic* White = nullptr;
	UMaterialInstanceDynamic* Green = nullptr;
	double Lit = -1;
	double Round = 30;
	double Slow = 0; // the speed without its small jumps, in metres a second
};

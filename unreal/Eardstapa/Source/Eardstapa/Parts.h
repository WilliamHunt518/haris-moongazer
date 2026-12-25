#pragma once

#include "CoreMinimal.h"

class UProceduralMeshComponent;
class UStaticMeshComponent;

/** Vehicles and cockpits are put together from the engine's plain shapes. All in metres from the middle of what they are
    put under; X is forwards and Y to the right. Kind is one of APlace::EKind, for the thermal camera. */
namespace Parts
{
	extern const TCHAR* const Cube;
	extern const TCHAR* const Ball;
	extern const TCHAR* const Drum;

	UStaticMeshComponent* Add(USceneComponent* Under, int32 Kind, const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn = FRotator::ZeroRotator);
	UStaticMeshComponent* Rod(USceneComponent* Under, int32 Kind, const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour);

	/** A solid with flat sides: a convex outline (X and Z of each corner, in order) drawn out to both sides, half as wide as Low says
	    at its lowest and High at its highest. Middle is taken off all of it. */
	UProceduralMeshComponent* Prism(USceneComponent* Under, int32 Kind, const TArray<FVector2D>& Outline, double Low, double High, const FLinearColor& Colour, const FVector& Middle = FVector::ZeroVector);

	/** The blur of rotors has a brightness of its own, which must go down with the light outside (Dark from 0 to 1). */
	void DimRotors(const AActor& Of, double Dark);

	/** Gives it a material from Content/Look instead: Lamp shines, and one can see through Rotor. */
	void Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour);
}

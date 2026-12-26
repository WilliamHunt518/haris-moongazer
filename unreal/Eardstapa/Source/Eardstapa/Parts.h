#pragma once

#include "CoreMinimal.h"

class UMaterialInstanceDynamic;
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

	/** A cut through a rounded body: where along it, how high its middle is, and half its width and height. A body is several, from
	    the front backwards. */
	struct FRing { double X, Z, W, H; };

	/** A point of the skin; the angle goes from the top over the right, in degrees. Out moves it off the skin, in metres. */
	FVector Skin(const TArray<FRing>& Rings, double X, double Angle, double Out = 0);

	/** Part of a skin, from one X back to another and from one angle to another. bInside: to be seen from within. */
	UProceduralMeshComponent* Loft(USceneComponent* Under, int32 Kind, const TArray<FRing>& Rings, double Front, double Back, double From, double To, double Out, const FLinearColor& Colour, const FVector& Middle = FVector::ZeroVector, bool bInside = false);

	/** A wing or a fin: from the front of its root to the front of its tip, and how long each is, front to back. Thick is a share of that. */
	UProceduralMeshComponent* Fin(USceneComponent* Under, int32 Kind, const FVector& Root, double RootLong, const FVector& Tip, double TipLong, double Thick, const FLinearColor& Colour);

	/** Something that shines on a panel, all in one material. */
	UStaticMeshComponent* Mark(USceneComponent* Under, const TCHAR* Shape, const FVector& At, const FVector& Metres, UMaterialInstanceDynamic* Colour, const FRotator& Turn = FRotator::ZeroRotator);

	/** A number of a few figures, each of seven bars, on a panel whose X goes up, Y to the right and Z towards the eye. */
	struct FFigures
	{
		void Build(USceneComponent* Under, const FVector& At, double Tall, int32 Count, UMaterialInstanceDynamic* Colour, double Thin = 0.0035);
		void Write(int32 Number, bool bShown = true, bool bZeros = false);
		void MoveTo(double Up); // along X
		TArray<UStaticMeshComponent*> Bars; // of the actor, and gone with it
	};

	/** The blur of rotors has a brightness of its own, which must go down with the light outside (Dark from 0 to 1). */
	void DimRotors(const AActor& Of, double Dark);

	/** Gives it a material from Content/Look instead: Lamp shines, and one can see through Rotor. */
	void Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour);
}

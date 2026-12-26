#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Mast.generated.h"

/** The camera at the hub: a head on a mast, that turns to one vehicle after another and stays on it. */
UCLASS()
class AMast : public AActor
{
	GENERATED_BODY()

public:
	AMast();

	/** Top is the middle of the lens, Ground how high the ground is there, both in the world's centimetres. */
	void Stand(const FVector& Top, double Ground);

	/** Every frame. Without a target it looks slowly round. */
	void Turn(const FVector* Target, double Seconds);

	FRotator Way() const { return FRotator(Pitch.At, Yaw.At, 0); }

private:
	/** A motor: no faster than it can, no harder than it can, and it doesn't swing past where it is going. */
	struct FAxis
	{
		double At = 0;      // degrees
		double Speed = 0;   // degrees a second
		double Goal = 0;    // the last one, to go along with a target that moves
		double Going = 0;
		void To(double NewGoal, double Seconds, bool bRound);
	};
	FAxis Yaw, Pitch;
	FVector Stood = FVector::ZeroVector;

	UPROPERTY()
	TObjectPtr<USceneComponent> Foot;
	UPROPERTY()
	TObjectPtr<USceneComponent> Neck;  // turns
	UPROPERTY()
	TObjectPtr<USceneComponent> Head;  // and tilts
};

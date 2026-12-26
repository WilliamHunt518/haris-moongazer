#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Mast.generated.h"

/** The camera at the hub: a head on a mast, that turns to one vehicle after another and stays on it. */
class APlace;

UCLASS()
class AMast : public AActor
{
	GENERATED_BODY()

public:
	AMast();

	/** Where the middle of the lens is to be. Among trees the mast is pulled out further, until it looks over them. */
	void Stand(const FVector& Top, const APlace& Place);

	/** Every frame. Without a target it looks slowly round. */
	void Turn(const FVector* Target, double Seconds);

	/** The most zoom with which what it turns to is in the picture yet: once there it zooms in, as somebody would who works it. */
	double Zoom() const;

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
	bool bOnto = false; // something
	FVector Stood = FVector::ZeroVector;

	UPROPERTY()
	TObjectPtr<USceneComponent> Foot;
	UPROPERTY()
	TObjectPtr<USceneComponent> Neck;  // turns
	UPROPERTY()
	TObjectPtr<USceneComponent> Head;  // and tilts
};

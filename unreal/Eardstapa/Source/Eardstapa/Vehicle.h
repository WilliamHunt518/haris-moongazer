#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Vehicle.generated.h"

/** A drone, truck or boat, made of the engine's plain shapes, that glides to where HARIS last had it. */
UCLASS()
class AVehicle : public AActor
{
	GENERATED_BODY()

public:
	AVehicle();
	virtual void Tick(float DeltaSeconds) override;

	void Shape(const FString& Kind);
	void MoveTo(const FVector& Where, double Yaw);

private:
	void Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour);

	FVector Goal = FVector::ZeroVector;
	double GoalYaw = 0;
	double Speed = 0;   // centimetres a second, and degrees a second, until the next news
	double Turning = 0;
	bool bPlaced = false;
};

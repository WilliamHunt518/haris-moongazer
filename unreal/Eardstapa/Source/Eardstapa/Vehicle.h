#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Vehicle.generated.h"

class UStaticMeshComponent;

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
	/** In metres from the middle of the drone, or for the others from the ground under it; X is forwards and Y to the right. */
	UStaticMeshComponent* Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn = FRotator::ZeroRotator);
	UStaticMeshComponent* Rod(const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour);
	void Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour);

	UPROPERTY()
	TArray<TObjectPtr<UStaticMeshComponent>> Blades; // of a drone: the rotors, two of which turn the other way

	FVector Goal = FVector::ZeroVector;
	double GoalYaw = 0;
	double Speed = 0;   // centimetres a second, and degrees a second, until the next news
	double Turning = 0;
	bool bPlaced = false;
};
